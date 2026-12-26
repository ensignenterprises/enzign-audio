@testable import EnzignArchive
import XCTest

final class AppleMusicArtistTests: XCTestCase {
    private func places(_ credits: [String]) -> [String: [Int]] {
        Dictionary(uniqueKeysWithValues: AppleMusicArtist.list(credits: credits).map { ($0.name, $0.positions) })
    }

    func testArtistsAreListedByNameWithTheirSongsInOrder() {
        let artists = AppleMusicArtist.list(credits: ["Cleo", "ana", "Ben", "Ana ", ""])
        XCTAssertEqual(artists.map(\.name), ["ana", "Ben", "Cleo"])
        XCTAssertEqual(artists.first?.positions, [1, 3])
    }

    func testASharedCreditAlsoCountsForAnArtistCreditedAlone() {
        XCTAssertEqual(
            places(["Ana", "Ana & Ben", "Cleo, Ana & Ben", "Cleo feat. Ana"]),
            ["Ana": [0, 1, 2, 3], "Ana & Ben": [1], "Cleo, Ana & Ben": [2], "Cleo feat. Ana": [3]]
        )
    }

    func testABandWithAnAmpersandStaysWhole() {
        XCTAssertEqual(places(["Salt & Stone", "Salt & Stone", "Wind, Sand & Sea"]), ["Salt & Stone": [0, 1], "Wind, Sand & Sea": [2]])
    }
}
