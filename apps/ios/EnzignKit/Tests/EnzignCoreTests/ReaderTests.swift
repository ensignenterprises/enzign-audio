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
        let books = ["Saga Vol 2", "Saga - Book 1", "Standalone", "Another"].map {
            ReaderBook(id: UUID(), title: $0, position: ReaderPosition(), lastOpened: Date())
        }
        let shelves = readerShelves(books)
        XCTAssertEqual(shelves.map(\.title), ["Bookshelf", "Saga"])
        XCTAssertEqual(shelves[0].books.map(\.book.title), ["Another", "Standalone"])
        XCTAssertEqual(shelves[1].books.map(\.volume), [1, 2])
    }

    func testStoreImportsReadsAndRemoves() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = ReaderStore(directory: directory)
        let book = try store.importBook(named: "Tale.txt", data: Data("Chapter 1\nOnce.\nChapter 2\nTwice.".utf8))
        XCTAssertEqual(try store.books().map(\.title), ["Tale"])
        let document = try XCTUnwrap(store.document(book.id))
        XCTAssertEqual(document.chapters.count, 2)
        XCTAssertEqual(document.percentage(chapter: 0, block: 0), 25)
        XCTAssertEqual(document.percentage(chapter: 1, block: 0), 100)
        try store.savePosition(ReaderPosition(chapter: 1, block: 0, percent: 50), book: book.id)
        XCTAssertEqual(try store.books().first?.position.chapter, 1)
        try store.saveSettings(ReaderSettings(font: .sansSerif, size: .large))
        XCTAssertEqual(try store.settings().size, .large)
        try store.remove(book.id)
        XCTAssertTrue(try store.books().isEmpty)
    }
}
