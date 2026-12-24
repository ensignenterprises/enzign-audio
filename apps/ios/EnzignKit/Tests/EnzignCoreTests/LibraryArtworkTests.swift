import EnzignAPI
@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

/** Serves covers whose bytes are the requested path, and can hold requests open. */
private final class CoverServer: ClientTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var _asked: [String] = []
    private var held: [CheckedContinuation<Void, Never>] = []
    private var _holding = false
    var status = 200

    var asked: [String] { lock.withLock { _asked } }
    var waiting: Int { lock.withLock { held.count } }

    func hold() { lock.withLock { _holding = true } }

    func release() {
        let open = lock.withLock {
            _holding = false
            defer { held = [] }
            return held
        }
        open.forEach { $0.resume() }
    }

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL _: URL, operationID _: String) async throws -> (HTTPResponse, HTTPBody?) {
        let path = request.path ?? ""
        await withCheckedContinuation { continuation in
            let wait = lock.withLock {
                _asked.append(path)
                if _holding { held.append(continuation) }
                return _holding
            }
            if !wait { continuation.resume() }
        }
        var response = HTTPResponse(status: .init(code: status))
        response.headerFields[.contentType] = status == 200 ? "image/jpeg" : "application/problem+json"
        let problem = #"{"type":"about:blank","title":"No cover","status":404}"#
        return (response, HTTPBody(status == 200 ? path : problem))
    }
}

@MainActor
final class LibraryArtworkTests: XCTestCase {
    private let server = CoverServer()
    private var time = Date(timeIntervalSince1970: 1000)

    private func artwork(limit: Int = 100, bytes: Int = 10, edge: Int = 0) -> LibraryArtwork<String> {
        LibraryArtwork(client: makeClient(server), limit: limit) {
            [unowned self] in time
        } decode: { data in
            .init(image: String(decoding: data, as: UTF8.self), bytes: bytes, edge: edge)
        }
    }

    private func settle(until ready: () -> Bool) async {
        for _ in 0..<2000 where !ready() { try? await Task.sleep(nanoseconds: 1_000_000) }
        XCTAssertTrue(ready())
    }

    func testLoadsACoverOnceAndKeepsIt() async {
        let artwork = artwork()
        let album = CoverItem(.album, "a1")
        XCTAssertNil(artwork.cached(album))
        let loaded = await artwork.load(album)
        XCTAssertEqual(loaded, "/library/covers/album/a1")
        XCTAssertEqual(artwork.cached(album), loaded)
        _ = await artwork.load(album)
        XCTAssertEqual(server.asked.count, 1)
    }

    func testAsksForAMissingCoverAgainOnlyAfterAMinute() async {
        let artwork = artwork()
        let book = CoverItem(.book, "b1")
        server.status = 404
        for _ in 0..<2 {
            let loaded = await artwork.load(book)
            XCTAssertNil(loaded)
        }
        XCTAssertEqual(server.asked.count, 1)
        time += 61
        server.status = 200
        let loaded = await artwork.load(book)
        XCTAssertEqual(loaded, "/library/covers/book/b1")
    }

    func testRemembersALimitedNumberOfMissingCovers() async {
        let artwork = artwork()
        server.status = 404
        for id in 0..<600 {
            time += 0.01
            _ = await artwork.load(CoverItem(.album, "\(id)"))
        }
        XCTAssertEqual(artwork.missing.count, 512)
        XCTAssertNil(artwork.missing[CoverItem(.album, "0")])
        XCTAssertNotNil(artwork.missing[CoverItem(.album, "599")])
    }

    func testAServerErrorIsNotRememberedAsMissing() async {
        let artwork = artwork()
        server.status = 500
        let failed = await artwork.load(CoverItem(.track, "t1"))
        XCTAssertNil(failed)
        server.status = 200
        let loaded = await artwork.load(CoverItem(.track, "t1"))
        XCTAssertNotNil(loaded)
    }

    func testDropsTheLeastRecentlyUsedCoverPastTheLimit() async {
        let artwork = artwork(limit: 20)
        let items = ["1", "2", "3"].map { CoverItem(.album, $0) }
        _ = await artwork.load(items[0])
        _ = await artwork.load(items[1])
        XCTAssertNotNil(artwork.cached(items[0]))
        _ = await artwork.load(items[2])
        XCTAssertNotNil(artwork.cached(items[0]))
        XCTAssertNil(artwork.cached(items[1]))
        XCTAssertNotNil(artwork.cached(items[2]))
    }

    func testLoadsTwoAtATimeAndSkipsCoversNoLongerWanted() async {
        let artwork = artwork()
        server.hold()
        let first = (1...2).map { id in Task { await artwork.load(CoverItem(.album, "\(id)")) } }
        await settle { server.waiting == 2 }
        let scrolledAway = Task { await artwork.load(CoverItem(.album, "3")) }
        let wanted = Task { await artwork.load(CoverItem(.album, "4")) }
        try? await Task.sleep(nanoseconds: 20_000_000)
        XCTAssertEqual(server.asked.count, 2)
        scrolledAway.cancel()
        let skipped = await scrolledAway.value
        XCTAssertNil(skipped)
        server.release()
        for task in first {
            let image = await task.value
            XCTAssertNotNil(image)
        }
        let image = await wanted.value
        XCTAssertEqual(image, "/library/covers/album/4")
        XCTAssertFalse(server.asked.contains("/library/covers/album/3"))
    }

    func testAsksForTheSizeShownAndUsesALargerOne() async {
        XCTAssertEqual([162, 225, 226, 420, 452, .infinity].map { CoverSize(pixels: $0) }, [.row, .row, .shelf, .shelf, .player, .player])
        let artwork = artwork()
        let album = CoverItem(.album, "a1")
        let row = await artwork.load(album, .row)
        XCTAssertEqual(row, "/library/covers/album/a1?size=192")
        XCTAssertNil(artwork.cached(album, .shelf))
        XCTAssertEqual(artwork.anySize(album), row)
        let player = await artwork.load(album)
        XCTAssertEqual(player, "/library/covers/album/a1")
        let shelf = await artwork.load(album, .shelf)
        XCTAssertEqual(shelf, player)
        XCTAssertEqual(server.asked.count, 2)
    }

    func testAnOlderServerSendsEachCoverOnce() async {
        let artwork = artwork(edge: 768)
        let album = CoverItem(.album, "a1")
        for size in CoverSize.allCases { _ = await artwork.load(album, size) }
        XCTAssertEqual(server.asked.count, 1)
    }

    func testPicksTheCoverForShelvesAndTheQueue() throws {
        XCTAssertEqual(ShelfEntry(id: "a", title: "", artist: nil, isBook: false).cover, CoverItem(.album, "a"))
        XCTAssertEqual(ShelfEntry(id: "b", title: "", artist: nil, isBook: true).cover, CoverItem(.book, "b"))
        XCTAssertNil(ShelfEntry(id: "f", title: "", artist: nil, isBook: true, folderCard: true).cover)
        let track = try JSONDecoder().decode(LibraryTrack.self, from: Data(#"""
            {"id":"t","title":"Song","durationMs":1000,"codec":"mp3","hasCover":true,"chapters":[],"mediaUrl":"/m"}
            """#.utf8))
        XCTAssertEqual(QueueItem(track: track, artist: nil, collection: nil).cover, CoverItem(.track, "t"))
        XCTAssertEqual(QueueItem(track: track, artist: nil, collection: nil, albumId: "a").cover, CoverItem(.album, "a"))
        XCTAssertEqual(QueueItem(track: track, artist: nil, collection: nil, bookId: "b").cover, CoverItem(.book, "b"))
    }
}
