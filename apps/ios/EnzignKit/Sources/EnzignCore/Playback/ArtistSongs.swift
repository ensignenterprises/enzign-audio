import EnzignAPI
import Foundation

/** An artist page can also include spoken files and tracks credited only at album level. */
public enum ArtistSongs {
    public static func load(
        artistID: String,
        page: (Int) async throws -> Components.Schemas.LibraryArtistTracksPage
    ) async throws -> [LibraryTrack] {
        var offset = 0
        var seen = Set<String>()
        var songs: [LibraryTrack] = []
        while true {
            try Task.checkCancellation()
            let response = try await page(offset)
            for track in response.items where track.bookId == nil && track.artistId == artistID {
                if seen.insert(track.id).inserted { songs.append(track) }
            }
            guard let next = response.nextOffset else { return songs }
            guard next > offset else { throw CocoaError(.coderReadCorrupt) }
            offset = next
        }
    }

    public static func start(_ songs: [LibraryTrack], avoiding currentID: String?) -> Int? {
        songs.indices.filter { songs[$0].id != currentID }.randomElement() ?? songs.indices.first
    }
}
