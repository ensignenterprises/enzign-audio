import MusicKit
import SwiftUI

/** Pages inside Apple Music: a playlist or album, and one artist's songs in it. */
enum AppleMusicRoute: Hashable {
    case collection(AppleMusicCollection)
    case artist(String, [AppleMusicSong])
}

/** Discard the detail view and its private results if permission changes in Settings. */
struct AppleMusicDetail: View {
    @Environment(\.dismiss) private var dismiss
    let model: AppleMusicModel
    let route: AppleMusicRoute

    var body: some View {
        if model.authorized {
            switch route {
            case let .collection(collection): AppleMusicCollectionView(model: model, collection: collection)
            case let .artist(name, songs): AppleMusicArtistView(model: model, name: name, songs: songs)
            }
        } else {
            Color.clear.onAppear { dismiss() }
        }
    }
}

/** A playlist or album: play all of it, or find a song or an artist in it. */
struct AppleMusicCollectionView: View {
    let model: AppleMusicModel
    let collection: AppleMusicCollection
    /** Nil until every song is there, so that a tap can queue all that follow. */
    @State private var songs: [AppleMusicSong]?
    @State private var artists: [AppleMusicArtist] = []
    @State private var problem: AppleMusicModel.Problem?
    @State private var retry = 0
    @State private var byArtist = false
    @State private var query = ""

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(spacing: 0) {
            if artists.count > 1 {
                Picker("Show", selection: $byArtist) {
                    Text("Songs").tag(false)
                    Text("Artists").tag(true)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            List {
                if term.isEmpty, songs?.isEmpty != true {
                    if case let .playlist(playlist) = collection {
                        AppleMusicPlayButton(play: { model.play(playlist) }, shuffle: { model.play(playlist, shuffle: true) })
                    } else {
                        AppleMusicPlayButton(play: { model.play(collection) })
                    }
                }
                if let songs {
                    if byArtist { artistRows(songs) } else { songRows(songs) }
                } else if let problem {
                    RetryRow(message: problem.message) { retry += 1 }.listRowBackground(Theme.background)
                } else {
                    ProgressView().tint(Theme.ivory).frame(maxWidth: .infinity).padding(20).listRowBackground(Theme.background)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            AppleMusicPlayerBar(playback: model.playback)
        }
        .background(Theme.background)
        .navigationTitle(collection.title)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search songs and artists")
        .task(id: retry) { if songs == nil { await load() } }
    }

    @ViewBuilder
    private func songRows(_ songs: [AppleMusicSong]) -> some View {
        let shown = term.isEmpty ? songs : songs.filter { $0.matches(term) }
        ForEach(shown) { song in
            AppleMusicSongRow(song: song) { model.play(songs, from: song) }
        }
        if shown.isEmpty { empty(songs) }
    }

    @ViewBuilder
    private func artistRows(_ songs: [AppleMusicSong]) -> some View {
        let shown = term.isEmpty ? artists : artists.filter { $0.name.localizedStandardContains(term) }
        ForEach(shown) { artist in
            NavigationLink(value: AppleMusicRoute.artist(artist.name, artist.positions.map { songs[$0] })) {
                HStack {
                    Text(artist.name).foregroundStyle(Theme.ivory).lineLimit(2)
                    Spacer()
                    Text("\(artist.positions.count)")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(Theme.muted)
                        .accessibilityLabel(artist.positions.count == 1 ? "1 song" : "\(artist.positions.count) songs")
                }
                .padding(.vertical, 8)
            }
            .listRowBackground(Theme.background)
        }
        if shown.isEmpty { empty(songs) }
    }

    private func empty(_ songs: [AppleMusicSong]) -> some View {
        Text(songs.isEmpty ? "No songs here yet." : "No matches.")
            .foregroundStyle(Theme.muted)
            .listRowBackground(Theme.background)
    }

    private func load() async {
        guard model.checkAccess() else { return }
        problem = nil
        do {
            let found = try await collection.songs()
            guard !Task.isCancelled, model.checkAccess() else { return }
            artists = AppleMusicArtist.list(credits: found.map(\.track.artistName))
            songs = found
        } catch {
            // Leaving the page cancels the load, and coming back starts it again.
            problem = model.requestProblem(for: error)
        }
    }
}

/** One artist's songs in a playlist or album, played without the others. */
struct AppleMusicArtistView: View {
    let model: AppleMusicModel
    let name: String
    let songs: [AppleMusicSong]

    var body: some View {
        VStack(spacing: 0) {
            List {
                // Starting at a song Apple no longer offers would play none of them.
                if let first = songs.first(where: { $0.track.playParameters != nil }) ?? songs.first {
                    AppleMusicPlayButton(play: { model.play(songs, from: first) })
                }
                ForEach(songs) { song in
                    AppleMusicSongRow(song: song) { model.play(songs, from: song) }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            AppleMusicPlayerBar(playback: model.playback)
        }
        .background(Theme.background)
        .navigationTitle(name)
    }
}

private struct AppleMusicPlayButton: View {
    let play: () -> Void
    var shuffle: (() -> Void)? = nil

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) { buttons }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading, spacing: 8) { buttons }
        }
        .listRowBackground(Theme.background)
        .listRowSeparator(.hidden)
    }

    @ViewBuilder private var buttons: some View {
        Button(action: play) { Label("Play", systemImage: "play.fill") }
            .buttonStyle(.borderedProminent)
            .foregroundStyle(Theme.background)
        if let shuffle {
            Button(action: shuffle) { Label("Shuffle", systemImage: "shuffle") }
                .buttonStyle(.bordered)
        }
    }
}

private struct AppleMusicSongRow: View {
    let song: AppleMusicSong
    let play: () -> Void

    var body: some View {
        Button(action: play) {
            AppleMusicLabel(
                title: song.track.title,
                subtitle: [song.track.artistName, song.track.albumTitle ?? ""].filter { !$0.isEmpty }.joined(separator: " · "),
                artwork: song.track.artwork,
                explicit: song.track.contentRating == .explicit
            )
        }
        .buttonStyle(.plain)
        .listRowBackground(Theme.background)
    }
}
