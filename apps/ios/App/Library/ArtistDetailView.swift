import EnzignAPI
import EnzignCore
import SwiftUI

struct ArtistDetailView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @State private var query = ""
    let artistId: String
    let name: String

    var body: some View {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        PagedList(kept: term.isEmpty) { client, offset in
            if offset == 0, !term.isEmpty { try await Task.sleep(for: .milliseconds(300)) }
            let page = try await client.listLibraryArtistTracks(
                path: .init(artistId: artistId),
                query: .init(limit: 50, offset: offset, q: term.isEmpty ? nil : term)
            ).ok.body.json
            return Page(items: page.items, next: page.nextOffset)
        } row: { track in
            Button { playback.playTracks([track], at: 0) } label: {
                AudioFileLabel(track: track)
            }
            .buttonStyle(.plain)
            .contextMenu { MusicQueueActions(track: track) }
        }
        .id(term)
        .safeAreaInset(edge: .top) { ArtistShuffle(artistID: artistId) }
        .navigationTitle(name)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search tracks")
        .onChange(of: query) { query = String(query.prefix(200)) }
    }
}

struct AudioFileLabel: View {
    let track: LibraryTrack

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(track.title).foregroundStyle(Theme.ivory)
                let credits = [track.artist, track.collection].compactMap { $0 }.joined(separator: " · ")
                if !credits.isEmpty {
                    Text(credits).font(.caption).foregroundStyle(Theme.muted)
                }
            }
            Spacer()
            Text(elapsedTime(Int64(track.durationMs))).font(.caption.monospacedDigit()).foregroundStyle(Theme.muted)
        }
        .contentShape(Rectangle())
    }
}
