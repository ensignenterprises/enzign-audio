@testable import EnzignCore
import EnzignAPI
import Foundation
import HTTPTypes
import XCTest

@MainActor
final class UnsentPlacesTests: XCTestCase {
    private let book = SharedBook(id: "first-id", title: "Test Book", format: .txt, sizeBytes: 4)

    private func place(_ revision: Int, chapter: Int, marks: [ReaderMark] = []) -> SharedReading {
        SharedReading(revision: revision, chapter: chapter, item: 1, offset: 0, percent: chapter * 10, marks: marks)
    }

    private func json(_ place: SharedReading) -> String {
        String(decoding: (try? JSONEncoder().encode(place)) ?? Data(), as: UTF8.self)
    }

    /** Answers GET with [stored], and PUT with each of [saves] in turn. */
    private func answers(stored: SharedReading, saves: [(Int, SharedReading?)]) -> @Sendable (HTTPRequest) throws -> (Int, String) {
        let stored = json(stored), saves = saves.map { ($0.0, $0.1.map(json) ?? "{}") }
        let puts = Counter()
        return { request in request.method == .get ? (200, stored) : saves[puts.next() - 1] }
    }

    private func saver(_ server: FakeTransport, _ unsent: UnsentPlaces) -> SharedPlaceSaver {
        SharedPlaceSaver(client: makeClient(server), book: book, unsent: unsent, opened: place(2, chapter: 1))
    }

    private func unsentPlaces() -> UnsentPlaces { UnsentPlaces(store: MemoryKeyValues(), pairingKey: "k") }

    func testAPlaceTheServerMissedIsThereWhenTheBookOpensAgain() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport { _ in throw NetworkDown() }
        try? await saver(server, unsent).save(place(0, chapter: 6))
        XCTAssertEqual(unsent[book]?.place.chapter, 6)

        // The reader closed, and the file was copied again in the meantime.
        let copied = SharedBook(id: "second-id", title: book.title, format: .txt, sizeBytes: 4)
        server.respond = answers(stored: place(2, chapter: 1), saves: [(200, place(3, chapter: 6))])
        let reopened = try await makeClient(server).settledPlace(in: copied, unsent: unsent)
        XCTAssertEqual(reopened.chapter, 6)
        XCTAssertEqual(reopened.revision, 3)
        XCTAssertNil(unsent[copied])
    }

    func testLostAnswersAreNotConflicts() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport { _ in throw NetworkDown() }
        let saver = saver(server, unsent)
        try? await saver.save(place(0, chapter: 2))
        // The server had taken chapter 2. The answer to chapter 3 is lost as well.
        server.respond = answers(stored: place(3, chapter: 2), saves: [(409, nil), (504, nil)])
        try? await saver.save(place(0, chapter: 3))
        server.respond = answers(stored: place(4, chapter: 3), saves: [(409, nil), (200, place(5, chapter: 4))])
        try await saver.save(place(0, chapter: 4))
        XCTAssertNil(unsent[book])
    }

    func testAnotherDeviceIsAConflictAndKeepsThePlace() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport(respond: answers(stored: place(9, chapter: 4), saves: [(409, nil)]))
        do {
            try await saver(server, unsent).save(place(0, chapter: 6))
            XCTFail("Another device changed the book")
        } catch { XCTAssertEqual(error.serverStatus, 409) }
        server.respond = answers(stored: place(9, chapter: 4), saves: [(200, place(10, chapter: 6))])
        let reopened = try await makeClient(server).settledPlace(in: book, unsent: unsent)
        XCTAssertEqual(reopened.chapter, 6)
        XCTAssertNil(unsent[book])
    }

    func testTheShelfAndTheOpenBookCanSendTheSamePlace() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport { _ in throw NetworkDown() }
        let saver = saver(server, unsent)
        try? await saver.save(place(0, chapter: 6))
        // The shelf sent it first, so the book's own try finds it there.
        server.respond = answers(stored: place(3, chapter: 6), saves: [(409, nil)])
        try await saver.save(place(0, chapter: 6))
        XCTAssertNil(unsent[book])
        server.respond = answers(stored: place(3, chapter: 6), saves: [(200, place(4, chapter: 7))])
        try await saver.save(place(0, chapter: 7))
    }

    func testANewPlaceIsKeptAndSentWhileAnEarlierSaveWaits() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport()
        let saver = saver(server, unsent)
        saver.keep(place(0, chapter: 2))
        let first = json(place(3, chapter: 2)), second = json(place(4, chapter: 6)), puts = Counter()
        // The reader goes on to chapter 6 while the first request is out.
        server.respond = { _ in (200, puts.next() == 1 ? first : second) }
        async let sending: Void = saver.send()
        await Task.yield()
        saver.keep(place(0, chapter: 6))
        XCTAssertEqual(unsent[book]?.place.chapter, 6)
        try await sending
        XCTAssertNil(unsent[book])
    }

    /** Runs [during] on the main actor while the first PUT is out, before its answer arrives. */
    private func send(
        _ saver: SharedPlaceSaver, _ server: FakeTransport, first: SharedReading,
        then rest: @escaping @Sendable (HTTPRequest) throws -> (Int, String), during: @escaping @MainActor @Sendable () -> Void
    ) async throws {
        let answer = json(first), puts = Counter()
        server.respond = { request in
            guard request.method == .put, puts.next() == 1 else { return try rest(request) }
            DispatchQueue.main.sync { MainActor.assumeIsolated(during) }
            return (200, answer)
        }
        try await saver.send()
    }

    func testALateAnswerToAClosedReaderBringsNothingBack() async throws {
        let unsent = unsentPlaces(), server = FakeTransport(), book = book
        let closed = saver(server, unsent)
        closed.keep(place(0, chapter: 2))
        let further = place(0, chapter: 6)
        let rest = answers(stored: place(5, chapter: 1), saves: [(409, nil)])
        try? await send(closed, server, first: place(3, chapter: 2), then: rest) {
            closed.keep(further)
            // The reopened book sent chapter 6, went back to chapter 1 and sent that too.
            unsent.forget(further, in: book)
        }
        XCTAssertNil(unsent[book])
    }

    func testAnUndoneChangeThatAnotherSaveSentIsUndoneThereToo() async throws {
        let unsent = unsentPlaces(), server = FakeTransport()
        let saver = saver(server, unsent)
        let start = place(0, chapter: 2), further = place(0, chapter: 6)
        saver.keep(start)
        // Meanwhile the shelf sent chapter 6.
        let rest = answers(stored: place(4, chapter: 6), saves: [(409, nil), (200, place(5, chapter: 2))])
        try await send(saver, server, first: place(3, chapter: 2), then: rest) {
            saver.keep(further)
            saver.keep(start)
        }
        XCTAssertNil(unsent[book])
        XCTAssertEqual(server.sent.count, 4)
    }

    func testUndoingAnUnsentHighlightStaysUndone() async throws {
        let unsent = unsentPlaces()
        let server = FakeTransport { _ in throw NetworkDown() }
        let saver = saver(server, unsent)
        try? await saver.save(place(0, chapter: 1, marks: [ReaderMark(chapter: 1, item: 1, note: "Added")]))
        try? await saver.save(place(0, chapter: 1))
        XCTAssertEqual(unsent[book]?.place.marks, [])
        server.respond = answers(stored: place(2, chapter: 1), saves: [])
        let settled = try await makeClient(server).settledPlace(in: book, unsent: unsent)
        XCTAssertEqual(settled.marks, [])
        XCTAssertNil(unsent[book])
    }

    func testALateAnswerDoesNotUndoGoingBack() async throws {
        let unsent = unsentPlaces()
        unsent.keep(KeptPlace(base: place(6, chapter: 7), place: place(6, chapter: 1)), in: book)
        // The shelf asked before the open book saved revision 6.
        let late = json(place(5, chapter: 5)), now = json(place(6, chapter: 7)), saved = json(place(7, chapter: 1)), gets = Counter()
        let server = FakeTransport { request in
            request.method == .get ? (200, gets.next() == 1 ? late : now) : (200, saved)
        }
        let settled = try await makeClient(server).settledPlace(in: book, unsent: unsent)
        XCTAssertEqual(settled.chapter, 1)
        XCTAssertNil(unsent[book])
    }

    func testEditsAfterALostAnswerSurviveARestart() {
        let note = ReaderMark(chapter: 5, item: 1, note: "Before"), removed = ReaderMark(chapter: 4, item: 1, note: "")
        let base = place(5, chapter: 5, marks: [note, removed])
        let turned = place(6, chapter: 6, marks: base.marks)
        // The server took the page turn. The reader then edited, removed and went back.
        let edited = place(5, chapter: 1, marks: [ReaderMark(chapter: 5, item: 1, note: "After")])
        let kept = KeptPlace(base: base, place: edited, sent: [turned.fingerprint, edited.fingerprint])
        XCTAssertEqual(kept.resolve(turned), edited.with(revision: 6))
    }

    func testOnlyWhatEachDeviceChangedIsMerged() {
        let mark = { (chapter: Int, note: String) in ReaderMark(chapter: chapter, item: 1, note: note) }
        let base = place(2, chapter: 3, marks: [mark(1, "Old"), mark(2, "Gone"), mark(3, "Both")])
        let here = place(2, chapter: 6, marks: [mark(1, "New"), mark(3, "Mine"), mark(5, "Here")])
        let there = place(4, chapter: 3, marks: [mark(1, "Old"), mark(2, "Gone"), mark(3, "Theirs"), mark(4, "There")])
        let merged = KeptPlace(base: base, place: here).resolve(there)
        XCTAssertEqual(merged.chapter, 6)
        XCTAssertEqual(merged.revision, 4)
        XCTAssertEqual(Set(merged.marks.map(\.note)), ["New", "Mine\nTheirs", "There", "Here"])

        let resolved = { (here: Int, there: Int) in
            KeptPlace(base: self.place(2, chapter: 3), place: self.place(2, chapter: here)).resolve(self.place(4, chapter: there)).chapter
        }
        // A device left open on an early page can't pull the place back.
        XCTAssertEqual(resolved(2, 6), 6)
        XCTAssertEqual(resolved(6, 2), 6)
        // Going back on purpose counts when the other device didn't move.
        XCTAssertEqual(resolved(1, 3), 1)
        XCTAssertEqual(resolved(3, 1), 1)
    }
}

private extension SharedPlaceSaver {
    func save(_ place: SharedReading) async throws {
        keep(place)
        try await send()
    }
}

private final class Counter: @unchecked Sendable {
    private var count = 0
    func next() -> Int {
        count += 1
        return count
    }
}
