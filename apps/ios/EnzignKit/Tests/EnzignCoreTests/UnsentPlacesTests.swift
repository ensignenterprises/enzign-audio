@testable import EnzignCore
import EnzignAPI
import Foundation
import HTTPTypes
import XCTest

final class UnsentPlacesTests: XCTestCase {
    private let book = SharedBook(id: "first-id", title: "Test Book", format: .txt, sizeBytes: 4)

    private func place(_ revision: Int, chapter: Int, marks: [ReaderMark] = []) -> SharedReading {
        SharedReading(revision: revision, chapter: chapter, item: 1, offset: 0, percent: chapter * 10, marks: marks)
    }

    private func json(_ place: SharedReading) -> String {
        String(decoding: (try? JSONEncoder().encode(place)) ?? Data(), as: UTF8.self)
    }

    func testAPlaceTheServerMissedIsThereWhenTheBookOpensAgain() async throws {
        let unsent = UnsentPlaces(store: MemoryKeyValues(), pairingKey: "k")
        let server = FakeTransport { _ in throw NetworkDown() }
        let client = makeClient(server)
        let saver = SharedPlaceSaver(client: client, book: book, unsent: unsent)
        do {
            _ = try await saver.save(place(2, chapter: 6))
            XCTFail("The server is unreachable")
        } catch {}

        // The reader closed, and the file was copied again in the meantime.
        let copied = SharedBook(id: "second-id", title: book.title, format: .txt, sizeBytes: 4)
        let before = json(place(2, chapter: 1)), after = json(place(3, chapter: 6))
        server.respond = { request in (200, request.method == .get ? before : after) }
        let reopened = try await client.settledPlace(in: copied, unsent: unsent)
        XCTAssertEqual(reopened.chapter, 6)
        XCTAssertEqual(reopened.revision, 3)
        XCTAssertNil(unsent[copied])
    }

    func testALostAnswerIsNotAConflictButAnotherDeviceIs() async throws {
        let unsent = UnsentPlaces(store: MemoryKeyValues(), pairingKey: "k")
        let server = FakeTransport { _ in throw NetworkDown() }
        let saver = SharedPlaceSaver(client: makeClient(server), book: book, unsent: unsent)
        _ = try? await saver.save(place(2, chapter: 2))
        let mine = json(place(3, chapter: 2)), saved = json(place(4, chapter: 3))
        let puts = Counter()
        server.respond = { request in
            if request.method == .get { return (200, mine) }
            return puts.next() == 1 ? (409, "{}") : (200, saved)
        }
        let result = try await saver.save(place(2, chapter: 3))
        XCTAssertEqual(result.revision, 4)
        XCTAssertNil(unsent[book])

        let theirs = json(place(9, chapter: 5))
        server.respond = { request in request.method == .get ? (200, theirs) : (409, "{}") }
        do {
            _ = try await saver.save(place(4, chapter: 4))
            XCTFail("Another device changed the book")
        } catch { XCTAssertEqual(error.serverStatus, 409) }
        XCTAssertEqual(unsent[book]?.chapter, 4)
    }

    func testTheFurthestPlaceWinsWithTheHighlightsOfBoth() {
        let here = place(2, chapter: 6, marks: [ReaderMark(chapter: 5, item: 1, note: "Here")])
        let there = place(4, chapter: 2, marks: [ReaderMark(chapter: 1, item: 1, note: "There")])
        let merged = resolvePlace(kept: here, server: there)
        XCTAssertEqual(merged.chapter, 6)
        XCTAssertEqual(merged.revision, 4)
        XCTAssertEqual(merged.marks.map(\.note), ["There", "Here"])
        // A device left open on an early page can't pull the place back.
        XCTAssertEqual(resolvePlace(kept: place(2, chapter: 2), server: place(4, chapter: 6)).chapter, 6)
        // Going back on purpose counts when nothing else changed.
        XCTAssertEqual(resolvePlace(kept: place(4, chapter: 1), server: place(4, chapter: 6)).chapter, 1)
    }
}

private final class Counter: @unchecked Sendable {
    private var count = 0
    func next() -> Int {
        count += 1
        return count
    }
}
