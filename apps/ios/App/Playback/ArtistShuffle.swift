import EnzignAPI
import EnzignCore
import SwiftUI

struct ArtistShuffle: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let artistID: String
    var currentID: String?
    @State private var loading = false
    @State private var message: String?

    var body: some View {
        VStack(spacing: 4) {
            Button {
                message = nil
                loading = true
            } label: {
                Label(loading ? "Loading songs…" : "Shuffle this artist", systemImage: "shuffle")
            }
            .buttonStyle(.bordered)
            .disabled(loading)
            if let message { Text(message).font(.footnote).foregroundStyle(Theme.muted) }
        }
        .task(id: loading) {
            guard loading else { return }
            defer { loading = false }
            do {
                let songs = try await ArtistSongs.load(artistID: artistID) { offset in
                    try await session.client.listLibraryArtistTracks(
                        path: .init(artistId: artistID), query: .init(limit: 50, offset: offset)
                    ).ok.body.json
                }
                try Task.checkCancellation()
                if let currentID, playback.queue?.item.id != currentID { return }
                guard let index = ArtistSongs.start(songs, avoiding: currentID) else {
                    message = "No songs for this artist."
                    return
                }
                playback.playTracks(songs, at: index, shuffle: true)
            } catch {
                if !Task.isCancelled { message = "Couldn’t load artist. Try again." }
            }
        }
    }
}
