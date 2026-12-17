import EnzignAPI
import EnzignCore
import XCTest

final class ArtistSongsTests: XCTestCase {
    func testAllPagesWithoutBooksDuplicatesOrGuestArtists() async throws {
        let artist = Components.Schemas.LibraryArtist(id: "one", name: "Singer")
        func track(_ id: String, artistID: String = "one", book: String? = nil) -> LibraryTrack {
            var track = LibraryTrack(id: id, mediaUrl: "/media/test", title: id, durationMs: 1000,
                                     codec: "aac", hasCover: false, chapters: [])
            track.artistId = artistID
            track.bookId = book
            return track
        }
        var pages: [Int] = []
        let songs = try await ArtistSongs.load(artistID: artist.id) { offset in
            pages.append(offset)
            if offset == 0 {
                return .init(artist: artist, items: [track("a"), track("spoken", book: "story")], nextOffset: 2)
            }
            return .init(artist: artist, items: [track("a"), track("guest", artistID: "two"), track("b")])
        }
        XCTAssertEqual(pages, [0, 2])
        XCTAssertEqual(songs.map(\.id), ["a", "b"])
        XCTAssertEqual(ArtistSongs.start(songs, avoiding: "a"), 1)
        XCTAssertEqual(ArtistSongs.start([track("a")], avoiding: "a"), 0)
        XCTAssertNil(ArtistSongs.start([], avoiding: nil))
    }
}
