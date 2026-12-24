import EnzignAPI
import EnzignCore
import SwiftUI

typealias PlaylistItem = Components.Schemas.PlaylistItem

/** A playlist's tracks: play, shuffle, reorder and remove. */
struct PlaylistDetailView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let id: String
    let name: String
    @State private var items: [PlaylistItem] = []
    @State private var loading = true
    @State private var failed = false
    @State private var changeFailed = false

    private var tracks: [LibraryTrack] { items.compactMap(\.track) }

    var body: some View {
        List {
            if !tracks.isEmpty {
                HStack(spacing: 12) {
                    Button { playback.playTracks(tracks, at: 0) } label: { Label("Play", systemImage: "play.fill") }
                        .buttonStyle(.borderedProminent)
                        .foregroundStyle(Theme.background)
                    Button { playback.playTracks(tracks, at: Int.random(in: tracks.indices), shuffle: true) } label: {
                        Label("Shuffle", systemImage: "shuffle")
                    }
                    .buttonStyle(.bordered)
                }
                .listRowBackground(Theme.background)
                .listRowSeparator(.hidden)
                if let downloads = session.downloads {
                    DownloadButton(downloads: downloads, kind: .playlist, itemId: id)
                        .listRowBackground(Theme.background)
                        .listRowSeparator(.hidden)
                }
            }
            if changeFailed {
                Text("Couldn’t change the playlist. Try again.").foregroundStyle(Theme.error).listRowBackground(Theme.background)
            }
            if loading {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Theme.background)
            } else if failed {
                RetryRow(message: "Couldn’t load the playlist.") { Task { await load() } }.listRowBackground(Theme.background)
            } else if items.isEmpty {
                Text("Add tracks from any album with the + button.").foregroundStyle(Theme.muted).listRowBackground(Theme.background)
            }
            ForEach(items, id: \.id) { item in
                Button {
                    if let index = tracks.firstIndex(where: { $0.id == item.track?.id }) { playback.playTracks(tracks, at: index) }
                } label: {
                    VStack(alignment: .leading) {
                        Text(item.track?.title ?? "Missing track").foregroundStyle(item.track == nil ? Theme.muted : Theme.ivory)
                        if let track = item.track {
                            Text([track.artist, track.collection].compactMap { $0 }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(Theme.muted)
                        }
                    }
                }
                .contextMenu { if let track = item.track { MusicQueueActions(track: track) } }
                .disabled(item.track == nil)
                .listRowBackground(Theme.background)
            }
            .onMove(perform: move)
            .onDelete(perform: remove)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle(name)
        .toolbar { EditButton() }
        .task { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        loading = items.isEmpty
        defer { loading = false }
        do {
            items = try await session.playlists.detail(id).items
            failed = false
        } catch {
            failed = true
        }
    }

    private func move(_ from: IndexSet, _ to: Int) {
        guard let source = from.first else { return }
        let destination = to > source ? to - 1 : to
        let ids = moved(items.map(\.id), from: source, to: destination)
        items.move(fromOffsets: from, toOffset: to)
        Task {
            changeFailed = !(await session.playlists.reorder(id, itemIds: ids))
            await load()
        }
    }

    private func remove(_ offsets: IndexSet) {
        let removed = offsets.map { items[$0].id }
        items.remove(atOffsets: offsets)
        Task {
            var ok = true
            for item in removed {
                if await !session.playlists.remove(item: item, from: id) { ok = false }
            }
            changeFailed = !ok
            await load()
            await session.playlists.refresh()
        }
    }
}
