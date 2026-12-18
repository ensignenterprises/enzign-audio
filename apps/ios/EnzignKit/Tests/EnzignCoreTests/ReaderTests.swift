@testable import EnzignCore
import Foundation
import XCTest

final class ReaderTests: XCTestCase {
    func testSplitsChaptersAtHeadings() {
        let text = "Preface line\n\nChapter 1\nFirst.\n\n\n# Chapter Two: Onward\nSecond.\n\n"
        let chapters = readerChapters(text)
        XCTAssertEqual(chapters.map(\.title), ["Beginning", "Chapter 1", "Chapter Two: Onward"])
        XCTAssertEqual(chapters[1].blocks, ["First."])
        XCTAssertEqual(chapters[2].blocks, ["Second."])
    }

    func testNarrationSkipsBlankParagraphsAndKeepsChapterBoundaries() {
        let chapters = readerChapters("Chapter 1\nFirst.\n\nSecond.\nChapter 2\nThird.")
        let words = ReaderWordIndex(chapters: chapters)
        let second = words.position(chapter: 0, block: 2)
        XCTAssertEqual(words.nextNarrationBlock(after: words.position(chapter: 0, block: 0)), second)
        XCTAssertEqual(words.nextNarrationBlock(after: second), words.position(chapter: 1, block: -1))
    }

    func testSplitsLongLinesAtSpaces() {
        let line = Array(repeating: "word", count: 400).joined(separator: " ")
        let blocks = readerChapters(line)[0].blocks
        XCTAssertGreaterThan(blocks.count, 1)
        XCTAssertTrue(blocks.allSatisfy { $0.count <= 960 })
        XCTAssertEqual(blocks.joined(), line)
    }

    func testRejectsBinaryAndOversizedText() {
        XCTAssertThrowsError(try readBookText(Data([0x00, 0x41])))
        XCTAssertThrowsError(try readBookText(Data([0xFF, 0xFE])))
        XCTAssertThrowsError(try readBookText(Data("   \n".utf8)))
        XCTAssertThrowsError(try readBookText(Data(count: maxReaderBookBytes + 1)))
        XCTAssertEqual(try readBookText(Data("\u{FEFF}Hello".utf8)), "Hello")
    }

    func testTitles() {
        XCTAssertEqual(readerTitle("  My Book.TXT "), "My Book")
        XCTAssertEqual(readerTitle(".txt"), "Untitled")
    }

    func testGroupsSeries() {
        let books = ["Vol. II — Saga", "Saga, Volume I", "Standalone", "Another"].map {
            ReaderBook(id: UUID(), title: $0, position: ReaderPosition(), lastOpened: Date())
        }
        let shelves = readerShelves(books)
        XCTAssertEqual(shelves.map(\.title), ["Saga", "Books"])
        XCTAssertEqual(shelves[1].books.map(\.book.title), ["Standalone", "Another"])
        XCTAssertEqual(shelves[0].books.map(\.volume), [1, 2])
    }

    func testWordOffsetsRoundTripAndSentenceSkipsUseUTF16() throws {
        let body = "🌲 First isn't hard. Second is here! Last."
        let ranges = readerWords(body)
        XCTAssertEqual(ranges.map { (body as NSString).substring(with: $0) },
                       ["First", "isn't", "hard", "Second", "is", "here", "Last"])
        let words = ReaderWordIndex(chapters: readerChapters(body))
        let at = words.position(chapter: 0, block: 0, offset: 3)
        XCTAssertEqual(at.percent, 50)
        XCTAssertEqual(words.skipSentence(at: at, forward: false).offset, 0)
        XCTAssertEqual(words.skipSentence(at: at, forward: true).offset, 6)
        XCTAssertEqual(try JSONDecoder().decode(ReaderPosition.self, from: JSONEncoder().encode(at)), at)
        let legacy = Data(#"{"chapter":0,"block":3,"percent":50}"#.utf8)
        XCTAssertEqual(try JSONDecoder().decode(ReaderPosition.self, from: legacy).offset, 0)
        XCTAssertEqual(readerCoverHash("Book"), 678699352)
    }

    func testDragCancelsUnlandedRestoreAndAllowsProgressSaving() {
        var restore = ReaderScrollRestore()
        let first = UUID()
        XCTAssertFalse(restore.acceptsScrollPosition(for: first))
        XCTAssertTrue(restore.begin(first))
        XCTAssertFalse(restore.acceptsScrollPosition(for: first))
        restore.userDidScroll(canceling: first)
        XCTAssertTrue(restore.acceptsScrollPosition(for: first))
        XCTAssertFalse(restore.begin(first))
        XCTAssertTrue(restore.acceptsScrollPosition(for: first))
        let next = UUID()
        XCTAssertFalse(restore.acceptsScrollPosition(for: next))
        XCTAssertTrue(restore.begin(next))
        XCTAssertFalse(restore.acceptsScrollPosition(for: next))
    }

    func testDragCanCancelRestoreBeforeItsLayoutTaskRuns() {
        var restore = ReaderScrollRestore()
        let request = UUID()
        restore.userDidScroll(canceling: request)
        XCTAssertFalse(restore.begin(request))
        XCTAssertTrue(restore.acceptsScrollPosition(for: request))
    }

    func testAcceptsWholeLongTextBook() throws {
        let text = String(repeating: "An invented page.\n", count: 180_000)
        XCTAssertEqual(try readBookText(Data(text.utf8)), text)
    }

    func testStoreImportsReadsAndRemoves() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = ReaderStore(directory: directory)
        let book = try store.importBook(named: "Tale.txt", data: Data("Chapter 1\nOnce.\nChapter 2\nTwice.".utf8))
        XCTAssertEqual(try store.books().map(\.title), ["Tale"])
        let document = try XCTUnwrap(store.document(book.id))
        XCTAssertEqual(document.chapters.count, 2)
        XCTAssertEqual(document.percentage(chapter: 0, block: 0), 33)
        XCTAssertEqual(document.percentage(chapter: 1, block: 0), 83)
        try store.savePosition(ReaderPosition(chapter: 1, block: 0, percent: 50), book: book.id)
        XCTAssertEqual(try store.books().first?.position.chapter, 1)
        try store.saveSettings(ReaderSettings(font: .sansSerif, size: .large))
        XCTAssertEqual(try store.settings().size, .large)
        try store.remove(book.id)
        XCTAssertTrue(try store.books().isEmpty)
    }
}
