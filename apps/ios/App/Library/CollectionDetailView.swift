import EnzignAPI
import EnzignCore
import SwiftUI

/** An album's tracks or a book's parts and chapters, with play, resume and favorites. */
struct CollectionDetailView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @Environment(\.dismiss) private var dismiss
    let entry: ShelfEntry
    @State private var album: LibraryAlbumDetail?
    @State private var book: LibraryBookDetail?
    @State private var serverPosition: ServerProgress?
    @State private var loading = true
    @State private var adding: String?
    @State private var query = ""
    @State private var deleting: [LibraryTrack] = []
    @State private var deleteFailed = false

    private var tracks: [LibraryTrack] { book?.parts ?? album?.tracks ?? [] }

    private var currentEntry: ShelfEntry {
        book.map { ShelfEntry($0.book) } ?? album.map { ShelfEntry($0.album) } ?? entry
    }

    var body: some View {
        List {
            header.listRowBackground(Theme.background).listRowSeparator(.hidden)
            if loading {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Theme.background)
            } else if album == nil, book == nil {
                RetryRow(message: "Couldn’t load the tracks.") { Task { await load() } }.listRowBackground(Theme.background)
            }
            let visible = tracks.enumerated().filter { $0.element.matchesLibraryDetail(query) }
            if tracks.count > 0, visible.isEmpty {
                Text("No matching tracks").foregroundStyle(Theme.muted).listRowBackground(Theme.background)
            }
            ForEach(visible, id: \.element.id) { index, track in
                trackRow(track, index: index)
                    .contextMenu { if !entry.isBook { MusicQueueActions(track: track) } }
                    .swipeActions(allowsFullSwipe: false) {
                        if session.connection.onDevice {
                            Button("Delete", systemImage: "trash", role: .destructive) { deleting = [track] }
                        }
                    }
                if entry.isBook {
                    ForEach(track.chapters.sorted { $0.startMs < $1.startMs }, id: \.startMs) { chapter in
                        Button { play(index, at: Int64(chapter.startMs)) } label: {
                            HStack {
                                Text(chapter.title).foregroundStyle(Theme.muted)
                                Spacer()
                                Text(elapsedTime(Int64(chapter.startMs))).font(.caption.monospacedDigit()).foregroundStyle(Theme.muted)
                            }
                            .padding(.leading, 20)
                        }
                        .listRowBackground(Theme.background)
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always),
                    prompt: entry.isBook ? "Search parts and chapters" : "Search tracks")
        .navigationTitle(currentEntry.title)
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .sheet(item: Binding(get: { adding.map(TrackRef.init) }, set: { adding = $0?.id })) { ref in
            AddToPlaylistSheet(trackId: ref.id)
        }
        .confirmationDialog(
            "Delete from this app? Your place in it is lost. The original files you added aren’t touched.",
            isPresented: Binding(get: { !deleting.isEmpty }, set: { if !$0 { deleting = [] } }),
            titleVisibility: .visible
        ) {
            let chosen = deleting
            Button(chosen.count == 1 ? "Delete" : "Delete \(chosen.count) files", role: .destructive) {
                Task { await delete(chosen) }
            }
        }
    }

    private func delete(_ chosen: [LibraryTrack]) async {
        let total = tracks.count
        let gone = await session.delete(chosen)
        deleteFailed = gone.count < chosen.count
        if gone.count == total { dismiss() } else { await load() }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .top, spacing: 16) {
                CoverArt(title: currentEntry.title, book: entry.isBook, item: currentEntry.cover, edge: entry.isBook ? 114 / bookRatio : 114)
                    .frame(width: 114, height: entry.isBook ? 114 / bookRatio : 114)
                VStack(alignment: .leading, spacing: 6) {
                    Text(currentEntry.title).font(Theme.serif(23)).foregroundStyle(Theme.ivory)
                    if let artist = currentEntry.artist { Text(artist).foregroundStyle(Theme.muted) }
                    FavoriteButton(kind: currentEntry.kind, id: currentEntry.itemId)
                }
            }
            if !tracks.isEmpty {
                Button {
                    let position = resumePosition
                    let index = tracks.firstIndex { $0.id == position?.partId }
                    play(index ?? 0, at: index == nil ? 0 : position?.positionMs ?? 0)
                } label: {
                    Label(resumePosition == nil ? "Play" : "Resume", systemImage: "play.fill")
                        .frame(minWidth: 140)
                }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.background)
                if let downloads = session.downloads {
                    DownloadButton(downloads: downloads, kind: entry.isBook ? .book : .album, itemId: entry.itemId)
                }
                if session.folders.access.isOwner { moveButton }
                if session.connection.onDevice {
                    Button("Delete all", systemImage: "trash", role: .destructive) { deleting = tracks }
                        .buttonStyle(.borderless)
                }
            }
            if deleteFailed { Text("Some files couldn’t be deleted. Try again.").foregroundStyle(Theme.error) }
        }
        .padding(.vertical, 8)
    }

    /** The page closes afterwards, because this album or story is gone from here. */
    private var moveButton: some View {
        MoveButton(title: currentEntry.title, target: entry.isBook ? .music : .spoken) {
            let kind: Operations.MoveLibraryItem.Input.Path.KindPayload = entry.isBook ? .book : .album
            guard await session.move(kind, entry.itemId, to: entry.isBook ? .music : .spoken) != nil else { return false }
            dismiss()
            return true
        }
    }

    private func trackRow(_ track: LibraryTrack, index: Int) -> some View {
        HStack(spacing: 12) {
            Button { play(index, at: 0) } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title).foregroundStyle(isCurrent(track) ? Theme.gold : Theme.ivory).lineLimit(2)
                        if let artist = track.artist, artist != entry.artist {
                            Text(artist).font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                        }
                    }
                    Spacer()
                    Text(elapsedTime(Int64(track.durationMs))).font(.caption.monospacedDigit()).foregroundStyle(Theme.muted)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            FavoriteButton(kind: .track, id: track.id)
            Button { adding = track.id } label: {
                Image(systemName: "text.badge.plus").accessibilityLabel("Add to playlist")
            }
            .buttonStyle(.borderless)
        }
        .listRowBackground(Theme.background)
    }

    private func isCurrent(_ track: LibraryTrack) -> Bool {
        playback.queue?.item.id == track.id
    }

    /** The newer of this device's and the server's place in the book. */
    private var resumePosition: BookPosition? {
        guard entry.isBook else { return nil }
        return newerPosition(
            local: playback.savedPosition(book: currentEntry.itemId),
            server: serverPosition
        )
    }

    private func play(_ index: Int, at milliseconds: Int64) {
        if let book {
            playback.playBook(book, at: index, positionMs: milliseconds)
        } else if let album {
            playback.playAlbum(album, at: index)
        }
        session.listened(currentEntry)
    }

    private func load() async {
        loading = true
        defer { loading = false }
        let id = entry.itemId
        if entry.isBook {
            // Another device may have listened further, so the book opens once that is known,
            // or without an answer soon at this device's own place.
            let client = session.client
            serverPosition = await within(.seconds(3)) {
                try await client.getProgress(path: .init(kind: .book, itemId: id)).ok.body.json
            }
            do {
                try await session.connection.savedFirst({ try await $0.getLibraryBook(path: .init(bookId: id)).ok.body.json }) {
                    book = $0
                    loading = false
                }
            } catch {
                if error.serverStatus == 404 { book = nil }
            }
        } else {
            do {
                try await session.connection.savedFirst({ try await $0.getLibraryAlbum(path: .init(albumId: id)).ok.body.json }) {
                    album = $0
                    loading = false
                }
            } catch {
                if error.serverStatus == 404 { album = nil }
            }
        }
    }
}

private struct TrackRef: Identifiable {
    let id: String
}

/** A heart that adds or removes a favorite on the server. */
struct FavoriteButton: View {
    @Environment(LibrarySession.self) private var session
    let kind: FavoriteKind
    let id: String

    var body: some View {
        let liked = session.favorites.contains(kind, id)
        Button {
            Task { await session.favorites.toggle(kind, id) }
        } label: {
            Image(systemName: liked ? "heart.fill" : "heart")
                .foregroundStyle(liked ? Theme.gold : Theme.muted)
                .accessibilityLabel(liked ? "Remove favorite" : "Favorite")
        }
        .buttonStyle(.borderless)
    }
}
