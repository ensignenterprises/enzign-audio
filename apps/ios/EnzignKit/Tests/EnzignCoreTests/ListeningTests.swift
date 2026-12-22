@testable import EnzignCore
import EnzignAPI
import Foundation
import XCTest

final class ListeningTests: XCTestCase {
    private func track(_ id: String, chapters: [(String, Int64)] = []) -> LibraryTrack {
        LibraryTrack(
            id: id, mediaUrl: "/api/v1/media/tracks/\(id)", title: "Track \(id)", durationMs: 60000,
            codec: "mp3", hasCover: false,
            chapters: chapters.map { .init(title: $0.0, startMs: $0.1, endMs: $0.1 + 1000) }
        )
    }

    func testBookCuesListChaptersInOrder() {
        let items = [
            QueueItem(track: track("p1", chapters: [("Two", 5000), ("One", 0), ("Dup", 5000)]), artist: nil, collection: "Book", bookId: "b1"),
            QueueItem(track: track("p2", chapters: [("Three", 1000)]), artist: nil, collection: "Book", bookId: "b1"),
        ]
        let queue = PlaybackQueue(items: items, start: 0)
        XCTAssertEqual(queue.cues.map(\.title), ["One", "Two", "Track p2", "Three"])
        XCTAssertEqual(queue.currentCue(in: queue.cues, positionMs: 6000), 1)
        XCTAssertEqual(queue.currentCue(in: queue.cues, positionMs: 10), 0)
    }

    func testAlbumsIgnoreChapters() {
        let item = QueueItem(track: track("t1", chapters: [("Intro", 0)]), artist: "A", collection: "Album")
        XCTAssertTrue(item.chapters.isEmpty)
        XCTAssertEqual(item.artist, "A")
    }

    func testShuffleStartsAtChosenTrackAndVisitsAll() {
        let items = (0..<8).map { QueueItem(track: track("t\($0)"), artist: nil, collection: nil) }
        var queue = PlaybackQueue(items: items, start: 3, shuffle: true, seed: 42)
        XCTAssertEqual(queue.item.id, "t3")
        var visited = [queue.current]
        while queue.advance() { visited.append(queue.current) }
        XCTAssertEqual(Set(visited), Set(0..<8))
        XCTAssertEqual(visited.count, 8)
        XCTAssertFalse(queue.hasNext)
        XCTAssertTrue(queue.back())
    }

    func testFormatsAreAddedToMediaPath() {
        let path = MediaFormats.path("/api/v1/media/tracks/t1")
        XCTAssertTrue(path.hasPrefix("/api/v1/media/tracks/t1?formats=mp3:mp3,mp4:aac"))
        XCTAssertNoThrow(try PairedOrigin.mediaURL(path))
        XCTAssertFalse(path.contains("mp4:mp3"))
        XCTAssertEqual(MediaFormats.path("/api/v1/media/tracks/t1", converted: true), "/api/v1/media/tracks/t1?formats=mp4:aac")
    }

    func testNewerPositionWins() {
        let old = Date(timeIntervalSince1970: 100)
        let new = Date(timeIntervalSince1970: 200)
        let local = BookPosition(bookId: "b", partId: "p1", positionMs: 10, updatedAt: new)
        let server = ServerProgress(
            kind: .book, id: "b", trackId: "p2", positionMs: 20, playbackRate: 1, hidden: false, updatedAt: old
        )
        XCTAssertEqual(newerPosition(local: local, server: server)?.partId, "p1")
        XCTAssertEqual(newerPosition(local: nil, server: server)?.partId, "p2")
        let finished = BookPosition(bookId: "b", partId: "p1", positionMs: 10, updatedAt: new, finished: true)
        XCTAssertNil(newerPosition(local: finished, server: server))
    }

    func testPositionLogUploadsEachPositionOnce() async {
        let log = PositionLog(store: MemoryKeyValues(), pairingKey: "k")
        log.save(BookPosition(bookId: "b1", partId: "p", positionMs: 5, updatedAt: Date(timeIntervalSince1970: 10)))
        log.save(BookPosition(bookId: "b2", partId: "p", positionMs: 5, updatedAt: Date(timeIntervalSince1970: 11)))
        var sent: [String] = []
        await log.flush { position in
            if position.bookId == "b2" { throw NetworkDown() }
            sent.append(position.bookId)
        }
        XCTAssertEqual(sent, ["b1"])
        XCTAssertEqual(log.pending().map(\.bookId), ["b2"])
        await log.flush { _ in throw ServerStatusError(status: 404, detail: nil) }
        XCTAssertTrue(log.pending().isEmpty)
        log.save(BookPosition(bookId: "b1", partId: "p", positionMs: 9, updatedAt: Date(timeIntervalSince1970: 20)))
        XCTAssertEqual(log.pending().map(\.positionMs), [9])
    }

    func testFolderAccessFromResult() {
        XCTAssertEqual(FolderAccess(.failure(ServerStatusError(status: 403, detail: nil))), .notOwner)
        XCTAssertEqual(FolderAccess(.failure(NetworkDown())), .unavailable)
        XCTAssertTrue(FolderAccess(.success(.init(setupNeeded: true, roots: []))).setupNeeded)
        XCTAssertEqual(FolderNotice(failure: ServerStatusError(status: 400, detail: "Not a folder")), .server("Not a folder"))
    }

    func testMovedReordersIds() {
        XCTAssertEqual(moved(["a", "b", "c"], from: 0, to: 2), ["b", "c", "a"])
        XCTAssertEqual(moved(["a", "b"], from: 0, to: 5), ["a", "b"])
    }

    func testElapsedTime() {
        XCTAssertEqual(elapsedTime(65000), "1:05")
        XCTAssertEqual(elapsedTime(3_725_000), "1:02:05")
    }
}
