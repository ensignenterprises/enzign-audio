@testable import EnzignCore
import EnzignAPI
import Foundation
import XCTest

final class ReaderPlaceTests: XCTestCase {
    private let text = "Chapter 1\nOne two three four.\n\nFive six.\nChapter 2\nSeven eight nine."
    private var document: ReaderDocument {
        ReaderDocument(book: ReaderBook(id: UUID(), title: "Synthetic", position: ReaderPosition(), lastOpened: .distantPast),
                       chapters: readerChapters(text))
    }

    private func at(_ chapter: Int, _ block: Int, _ offset: Int = 0) -> ReaderPosition {
        ReaderPosition(chapter: chapter, block: block, offset: offset)
    }

    func testEveryWordOfTheBookHasItsPlace() {
        let words = document.words
        for word in 0..<words.total { XCTAssertEqual(words.wordNumber(words.position(ofWord: word)), word) }
        XCTAssertEqual(words.position(ofWord: 6), words.position(chapter: 0, block: 2))
        XCTAssertEqual(words.position(ofWord: -5), words.position(chapter: 0, block: -1))
        XCTAssertEqual(words.position(ofWord: 999), words.position(chapter: 1, block: 0, offset: 2))
        XCTAssertEqual(words.preview(words.position(chapter: 0, block: 0, offset: 2)), "three four.")
    }

    func testTheButtonAddsOneBookmarkAndRemovesThoseOnThePage() {
        let words = document.words
        let page = ReaderSpan(top: at(0, 0, 1), bottom: at(0, 2, 0))
        let before = [ReaderBookmark(at(0, -1)), ReaderBookmark(at(1, 0))]
        let added = before.toggled(on: page, at: page.top, in: words)
        XCTAssertEqual(added.map(\.position), [at(0, -1), at(0, 0, 1), at(1, 0)])
        XCTAssertEqual(added.toggled(on: page, at: page.top, in: words), before)
        XCTAssertTrue(page.contains(page.bottom))
        XCTAssertFalse(page.contains(at(0, 2, 1)))
        // One from a longer copy shows at the end of this one, and goes away there.
        let end = ReaderSpan(top: at(1, 0, 0), bottom: at(1, 0, 2))
        XCTAssertEqual([ReaderBookmark(at(40, 7, 3))].toggled(on: end, at: end.top, in: words), [])
        let full = (0..<maxReaderBookmarks).map { ReaderBookmark(at(0, -1, $0)) }
        XCTAssertEqual(full.toggled(on: end, at: end.top, in: words), full)
    }

    func testBookmarksOfTwoDevicesAreMerged() {
        let mark = { (chapter: Int) in ReaderBookmark(chapter: chapter, item: 0, offset: 0) }
        let merged = mergedBookmarks(base: [mark(1), mark(2), mark(3)], here: [mark(1), mark(3), mark(4)], there: [mark(1), mark(2), mark(5)])
        XCTAssertEqual(Set(merged), [mark(1), mark(4), mark(5)])
    }

    func testLookingAroundEndsOnlyOnceItIsReading() {
        let start = Date(timeIntervalSince1970: 1000), home = at(0, 1, 2)
        func after(_ seconds: Double, words: Int) -> ReaderLookAround {
            var look = ReaderLookAround()
            look.jump(from: home, toWord: 500, speaking: false, now: start)
            look.moved(toWord: 500 + words, pageWords: 100, now: start.addingTimeInterval(seconds))
            return look
        }
        XCTAssertEqual(after(5, words: 900).home, home, "skimming")
        XCTAssertEqual(after(300, words: 20).home, home, "stayed on the page")
        XCTAssertTrue(after(300, words: 20).holds)
        XCTAssertNil(after(40, words: 280).home, "read a few pages")
        XCTAssertNil(after(90, words: 90).home, "read one page slowly")

        var look = after(5, words: 900)
        look.jump(from: at(3, 0), toWord: 10, speaking: false, now: start)
        XCTAssertEqual(look.home, home, "a second jump still leads back to the first place")
        look.jump(from: at(3, 0), toWord: 10, speaking: true, now: start)
        XCTAssertFalse(look.holds, "a voice takes the place along")
    }

    func testAfterAVoiceJumpedAlongItsPlaceIsTheOneToKeep() {
        var look = ReaderLookAround()
        look.jump(from: at(0, 1), toWord: 400, speaking: true)
        look.jump(from: at(4, 2), toWord: 900, speaking: false)
        XCTAssertEqual(look.home, at(4, 2))
        look.jump(from: at(9, 0), toWord: 100, speaking: false)
        XCTAssertEqual(look.home, at(4, 2))
    }

    @MainActor
    func testARemovedBookmarkStaysRemovedAndAnOldServerLosesNone() async throws {
        let mark = ReaderBookmark(chapter: 1, item: 1, offset: 0), other = ReaderBookmark(chapter: 6, item: 1, offset: 0)
        let book = SharedBook(id: "a", title: "Test Book", format: .txt, sizeBytes: 4)
        let unsent = UnsentPlaces(store: MemoryKeyValues(), pairingKey: "k")
        var place = SharedReading(revision: 2, chapter: 1, item: 1, offset: 0, percent: 10, marks: [], bookmarks: [])
        let client = makeClient(FakeTransport { _ in throw NetworkDown() })
        let saver = SharedPlaceSaver(client: client, book: book, unsent: unsent, opened: place)
        // The server took it, but the answer was lost. Another device read on with it.
        place.bookmarks = [mark]
        saver.keep(place)
        try? await saver.send()
        place.bookmarks = []
        saver.keep(place)
        try? await saver.send()
        let there = SharedReading(revision: 4, chapter: 5, item: 1, offset: 0, percent: 50, marks: [], bookmarks: [mark, other])
        XCTAssertEqual(unsent[book]?.resolve(there).bookmarks, [other])

        // Added again, it stays, also when the server had taken the removal.
        place.bookmarks = [mark]
        saver.keep(place)
        try? await saver.send()
        var without = there
        without.bookmarks = []
        let confirmed = SharedReading(revision: 2, chapter: 1, item: 1, offset: 0, percent: 10, marks: [], bookmarks: [mark])
        XCTAssertEqual(KeptPlace(base: confirmed, place: place, added: [mark]).resolve(without).bookmarks, [mark])
        XCTAssertEqual(unsent[book]?.added, [mark])
        let old = String(decoding: try JSONEncoder().encode(
            SharedReading(revision: 2, chapter: 1, item: 1, offset: 0, percent: 10, marks: [])), as: UTF8.self)
        _ = try await makeClient(FakeTransport { _ in (200, old) }).settledPlace(in: book, unsent: unsent)
        XCTAssertEqual(unsent.deviceBookmarks(in: book), [mark])
        unsent.changeOnDevice([other], gone: [mark], in: book)
        XCTAssertEqual(unsent.deviceBookmarks(in: book), [other])

        let many = (0..<maxReaderBookmarks).map { ReaderBookmark(chapter: $0, item: 9, offset: 0) }
        var full = there
        full.bookmarks = many
        let kept = KeptPlace(base: SharedReading(revision: 2, chapter: 1, item: 1, offset: 0, percent: 10, marks: [], bookmarks: []), place: place)
        XCTAssertEqual(kept.resolve(full).bookmarks, many)
        XCTAssertEqual(kept.overflow(full), [mark])
    }

    func testPagesCoverTheChapter() {
        let chapter = ReaderChapter(title: "Chapter", blocks: Array(repeating: String(repeating: "a", count: 400), count: 10))
        let pages = ReaderPages(chapter: chapter, textSize: 20, charactersPerLine: 40, linesPerPage: 20, gap: 0, blank: 0.5)
        XCTAssertEqual(pages.count, 6)
        XCTAssertEqual(pages.page(block: -1, part: 0), 1)
        XCTAssertEqual(pages.page(block: 4, part: 0), 3)
        XCTAssertEqual(pages.page(block: 9, part: 1), 6)
        XCTAssertEqual(ReaderPages(chapter: ReaderChapter(title: "", blocks: []), textSize: 20, charactersPerLine: 0,
                                   linesPerPage: 0, gap: 0, blank: 0).count, 1)
    }

    func testTheGuideMovesTwoLinesAtATime() {
        let lines = (0..<5).map { CGFloat($0 * 10)...CGFloat($0 * 10 + 10) }
        XCTAssertEqual(ReaderGuide.band(lines, top: 0), 0...20)
        XCTAssertEqual(ReaderGuide.next(lines, top: 0, forward: true), 20)
        XCTAssertEqual(ReaderGuide.next(lines, top: 20, forward: true), 40)
        XCTAssertNil(ReaderGuide.next(lines, top: 40, forward: true))
        XCTAssertEqual(ReaderGuide.next(lines, top: 10, forward: false), 0)
        XCTAssertNil(ReaderGuide.next(lines, top: 0, forward: false))
        XCTAssertEqual(ReaderGuide.band(lines, top: .greatestFiniteMagnitude), 40...50)
        XCTAssertNil(ReaderGuide.band([], top: 0))
    }

    func testBookmarksAndTheGuideAreKeptWithTheBook() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = ReaderStore(directory: folder)
        let book = try store.importBook(named: "Synthetic.txt", data: Data(text.utf8))
        try store.savePosition(at(1, 0), book: book.id, bookmarks: [ReaderBookmark(at(0, 0, 1))])
        try store.savePosition(at(1, 0, 1), book: book.id)
        XCTAssertEqual(try store.document(book.id)?.book.bookmarks, [ReaderBookmark(at(0, 0, 1))])
        var settings = try store.settings()
        XCTAssertFalse(settings.lineGuide)
        XCTAssertNil(settings.brightness)
        settings.lineGuide = true
        settings.brightness = 40
        XCTAssertEqual(settings.layout, .standard)
        settings.layout = .left
        try store.saveSettings(settings)
        XCTAssertTrue(try store.settings().lineGuide)
        XCTAssertEqual(try store.settings().brightness, 40)
        XCTAssertEqual(try store.settings().layout, .left)
    }

    func testTheEdgesOfThePageTurnItOnlyInTheOtherLayouts() {
        XCTAssertEqual([0.1, 0.5, 0.9].map { ReaderLayout.standard.turn(at: $0) }, [nil, nil, nil])
        for layout in [ReaderLayout.right, .left, .bottom] {
            XCTAssertEqual([0.1, 0.5, 0.9].map { layout.turn(at: $0) }, [false, nil, true])
        }
    }

    func testAnOlderServerLeavesBookmarksToTheDevice() {
        let old = SharedReading(revision: 2, chapter: 1, item: 1, offset: 0, percent: 10, marks: [])
        var updated = old
        updated.bookmarks = []
        XCTAssertTrue(old.isSamePlace(as: updated))
        XCTAssertEqual(old.fingerprint, updated.fingerprint)

        let mark = ReaderBookmark(chapter: 1, item: 1, offset: 0)
        var stored = updated.with(revision: 5)
        stored.bookmarks = [mark]
        // Kept by an older app, or while the server was older.
        XCTAssertEqual(KeptPlace(base: old, place: old).resolve(stored).bookmarks, [mark])
        var place = updated
        place.bookmarks = [mark]
        XCTAssertNotEqual(place.fingerprint, updated.fingerprint)
        XCTAssertNil(KeptPlace(base: updated, place: place).resolve(old).bookmarks)
        XCTAssertEqual(KeptPlace(base: updated, place: place).resolve(updated).bookmarks, [mark])

        let unsent = UnsentPlaces(store: MemoryKeyValues(), pairingKey: "k")
        let book = SharedBook(id: "a", title: "Test Book", format: .txt, sizeBytes: 4)
        unsent.keepOnDevice([mark], in: book)
        XCTAssertEqual(unsent.deviceBookmarks(in: SharedBook(id: "b", title: "Test Book", format: .txt, sizeBytes: 4)), [mark])
        unsent.keepOnDevice([], in: book)
        XCTAssertEqual(unsent.deviceBookmarks(in: book), [])
    }
}
