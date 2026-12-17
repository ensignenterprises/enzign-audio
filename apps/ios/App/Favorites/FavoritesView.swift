import EnzignCore
import SwiftUI

/** The profile's favorite albums, books and tracks. Tracks play together. */
struct FavoritesView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback

    var body: some View {
        let collections = session.favorites.items.compactMap(\.entry)
        let tracks = session.favorites.items.compactMap(\.track)
        List {
            if session.favorites.failed {
                RetryRow(message: "Couldn’t load favorites.") { Task { await session.favorites.refresh() } }
                    .listRowBackground(Theme.background)
            } else if collections.isEmpty, tracks.isEmpty {
                Text("Tap the heart on an album, book or track to keep it here.")
                    .foregroundStyle(Theme.muted)
                    .listRowBackground(Theme.background)
            }
            if !collections.isEmpty {
                Section("Albums and books") {
                    ForEach(collections) { ShelfRow(entry: $0) }
                }
            }
            if !tracks.isEmpty {
                Section("Tracks") {
                    ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                        Button { playback.playTracks(tracks, at: index) } label: {
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(track.title).foregroundStyle(Theme.ivory)
                                    Text([track.artist, track.collection].compactMap { $0 }.joined(separator: " · "))
                                        .font(.caption).foregroundStyle(Theme.muted)
                                }
                                Spacer()
                                FavoriteButton(kind: .track, id: track.id)
                            }
                        }
                        .contextMenu { MusicQueueActions(track: track) }
                        .listRowBackground(Theme.background)
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .refreshable { await session.favorites.refresh() }
        .task { await session.favorites.refresh() }
        .navigationTitle("Favorites")
    }
}
