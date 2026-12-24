@testable import EnzignCore
import EnzignAPI
import Foundation
import HTTPTypes
import XCTest

final class PlayLogTests: XCTestCase {
    private final class Clock: @unchecked Sendable {
        var now = Date(timeIntervalSince1970: 1_000)
    }

    private func item(_ id: String, album: String? = nil, book: String? = nil) -> QueueItem {
        let track = LibraryTrack(
            id: id, mediaUrl: "/api/v1/media/tracks/\(id)", title: "Song \(id)", artist: "Test Artist", durationMs: 1000,
            codec: "mp3", hasCover: false, chapters: [], collection: album.map { "Album \($0)" }, albumId: album
        )
        return QueueItem(track: track, artist: nil, collection: book.map { "Story \($0)" }, bookId: book)
    }

    func testAPlayCountsAsItsStoryItsAlbumOrTheSong() {
        XCTAssertEqual(PlaybackQueue(items: [item("1", album: "a"), item("2", album: "a")], start: 1).playedEntry.id, "album/a")
        // From Songs, a playlist, a folder or favorites the queue mixes albums.
        let mixed = PlaybackQueue(items: [item("1", album: "a"), item("2", album: "b")], start: 1).playedEntry
        XCTAssertEqual(mixed.id, "track/2")
        XCTAssertEqual(mixed.page.id, "album/b")
        XCTAssertEqual(mixed.page.title, "Album b")
        XCTAssertEqual(mixed.cover, CoverItem(.album, "b"))
        XCTAssertEqual(PlaybackQueue(items: [item("1", album: "a")], start: 0).playedEntry.id, "track/1")
        XCTAssertEqual(PlaybackQueue(items: [item("1")], start: 0).playedEntry.cover, CoverItem(.track, "1"))
        XCTAssertEqual(PlaybackQueue(items: [item("p", book: "s")], start: 0).playedEntry.id, "book/s")
    }

    func testPlaysTodayShowAboveLastNightAndSurviveARestart() {
        let store = MemoryKeyValues()
        let clock = Clock()
        let log = PlayLog(store: store, pairingKey: "k") { clock.now }
        let old = ShelfEntry(id: "old", title: "Last Night", artist: nil, isBook: false)
        log.record(ShelfEntry(song: "1", title: "One", artist: nil, albumId: "a", album: "A"))
        clock.now += 60
        log.record(ShelfEntry(song: "2", title: "Two", artist: nil, albumId: "b", album: "B"))
        let restarted = PlayLog(store: store, pairingKey: "k").plays
        XCTAssertEqual(recentEntries(listed: [old], listedAt: clock.now, plays: restarted).map(\.id), ["track/2", "track/1", "album/old"])
        // A play the server took before it listed is in its list, or was deleted there.
        var sent = restarted
        for index in sent.indices { sent[index].sentAt = clock.now }
        XCTAssertEqual(recentEntries(listed: [old], listedAt: clock.now + 1, plays: sent).map(\.id), ["album/old"])
    }

    func testPlaysWithoutAConnectionArriveLaterInOrder() async {
        let clock = Clock()
        let log = PlayLog(store: MemoryKeyValues(), pairingKey: "k") { clock.now }
        log.record(ShelfEntry(song: "1", title: "One", artist: nil, albumId: nil, album: "One"))
        clock.now += 1
        log.record(ShelfEntry(id: "s", title: "Story", artist: nil, isBook: true))
        let server = FakeTransport { _ in throw NetworkDown() }
        await log.flush(makeClient(server))
        XCTAssertEqual(log.plays.filter { $0.sentAt == nil }.count, 2)
        // A song that is gone from the library must not hold up the next one.
        server.respond = { request in ((request.path ?? "").hasSuffix("/track/1") ? 404 : 204, "{}") }
        await log.flush(makeClient(server))
        XCTAssertEqual(server.sent.map(\.path).suffix(2), ["/me/recents/track/1", "/me/recents/book/s"])
        XCTAssertTrue(log.plays.allSatisfy { $0.sentAt != nil })
    }
}
