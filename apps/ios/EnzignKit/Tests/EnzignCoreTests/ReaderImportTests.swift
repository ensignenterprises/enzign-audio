@testable import EnzignCore
import Foundation
import XCTest
import ZIPFoundation

final class ReaderImportTests: XCTestCase {
    private func epub(first: String) throws -> Data {
        let archive = try Archive(accessMode: .create)
        let files = [
            "META-INF/container.xml": #"<container><rootfile full-path="OPS/book.opf"/></container>"#,
            "OPS/book.opf": """
            <package><manifest>
            <item id="end" href="../Pages/Z.xhtml"/>
            <item id="start" href="A%20B.xhtml"/>
            </manifest><spine><itemref idref="start"/><itemref idref="end"/><itemref idref="start"/></spine></package>
            """,
            "OPS/A B.xhtml": first,
            "Pages/Z.xhtml": "<html><body><p>The end.</p></body></html>"
        ]
        for (name, text) in files {
            let bytes = Data(text.utf8)
            try archive.addEntry(with: name, type: .file, uncompressedSize: Int64(bytes.count),
                                 compressionMethod: .deflate) { offset, size in
                bytes.subdata(in: Int(offset)..<(Int(offset) + size))
            }
        }
        return try XCTUnwrap(archive.data)
    }

    func testEPUBFollowsSpineAndOmitsActiveContent() throws {
        let data = try epub(first: """
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ignored</title></head>
        <body><nav>Skip me</nav><h1>Chapter 1</h1><script>ignored</script>
        <p>First
        <em>line</em> &amp; more.</p><style>ignored</style></body></html>
        """)
        XCTAssertEqual(try readBookText(epubText(data)), "Chapter 1\nFirst line & more.\n\nThe end.")
        XCTAssertEqual(readerTitle("Book.EPUB"), "Book")
        XCTAssertEqual(readerTitle("Book.pdf"), "Book")
    }

    func testEPUBRejectsEntityDeclarationsAndOversizedOutput() throws {
        let entity = try epub(first: #"<!DOCTYPE html [<!ENTITY text "entity">]><html><body>&text;</body></html>"#)
        XCTAssertThrowsError(try epubText(entity))
        let large = try epub(first: "<html><body>" + String(repeating: "x", count: maxReaderBookBytes + 1) + "</body></html>")
        XCTAssertThrowsError(try epubText(large)) { XCTAssertEqual($0 as? ReaderImportError, .tooLarge) }
    }

    func testSharedPositionsAndNarrationSkipEmptyBlocksAndChapters() throws {
        let mark = ReaderMark(chapter: 0, item: 3, note: "Keep")
        let reading = SharedReading(revision: 3, chapter: 0, item: 3, offset: 1, percent: 24, marks: [mark])
        let data = Data("Chapter 1\nOne\n\nTwo words\nChapter 2\nChapter 3\nThree".utf8)
        let document = try ReaderDocument(sharedTitle: "Book", data: data, reading: reading)
        XCTAssertEqual(document.book.position.block, 2)
        XCTAssertEqual(document.book.marks, [mark])
        XCTAssertEqual(document.book.position.offset, 1)
        XCTAssertEqual(document.words.nextBlock(after: .init(block: 1))?.block, 2)
        XCTAssertEqual(document.words.nextBlock(after: .init(block: 2))?.chapter, 1)
        XCTAssertNil(document.words.nextBlock(after: .init(chapter: 2, block: 0)))
    }

    func testLocalHighlightsSurviveReopenAndRemoval() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = ReaderStore(directory: directory)
        let book = try store.importBook(named: "Book.txt", data: Data("First".utf8))
        let mark = ReaderMark(chapter: 0, item: 1, note: "Annotation")
        try store.savePosition(.init(), book: book.id, marks: [mark])
        let reopened = ReaderStore(directory: directory)
        XCTAssertEqual(try reopened.document(book.id)?.book.marks, [mark])
        try reopened.savePosition(.init(), book: book.id, marks: [])
        XCTAssertEqual(try store.document(book.id)?.book.marks, [])
    }
}
