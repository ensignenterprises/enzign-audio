@testable import EnzignCore
import Foundation
import XCTest

final class ReaderSearchTests: XCTestCase {
    private let text = """
    Chapter 1
    There were ninety-two steps to the lamp
    room, and Mara didn’t count them.

      “Leave the CAFÉ open,” she said to the keeper.
    Chapter 2
    The lamp room was dark. An old bell was lying in the sand by the lighthouse.
    """
    private var document: ReaderDocument {
        ReaderDocument(book: ReaderBook(id: UUID(), title: "Synthetic", position: ReaderPosition(), lastOpened: .distantPast),
                       chapters: readerChapters(text))
    }

    private func matches(_ query: String) -> [String] {
        let document = document
        return ReaderSearch(document).find(query).finds.map { document.words.snippet($0).match }
    }

    func testAPhraseIsFoundAcrossALineBreakInEveryChapter() {
        let search = ReaderSearch(document), found = search.find("lamp room")
        XCTAssertTrue(found.exact)
        XCTAssertEqual(found.finds.map { document.words.position(ofWord: $0.word).chapter }, [0, 1])
        XCTAssertEqual(document.words.snippet(found.finds[0]), ReaderSnippet(
            before: "…were ninety-two steps to the ", match: "lamp room",
            after: ", and Mara didn’t count them. “Leave the CAFÉ open,” she said to the keeper."))
        XCTAssertEqual(document.words.snippet(found.finds[1]).before, "The ")
    }

    func testCapitalsAccentsAndPunctuationDoNotMatter() {
        XCTAssertEqual(matches("DIDN'T count them leave the cafe"), ["didn’t count them. “Leave the CAFÉ"])
        XCTAssertEqual(matches("didnt"), ["didn’t"])
        XCTAssertEqual(matches("ninety two"), ["ninety-two"])
    }

    func testTheLastWordCanBeHalfTyped() {
        XCTAssertEqual(matches("the ligh"), ["the lighthouse"])
        XCTAssertEqual(matches("lig house"), [], "only the last word")
        XCTAssertEqual(matches("house"), ["lighthouse"], "inside a word when nothing starts with it")
    }

    func testAPhraseRememberedWrongFindsTheClosestPassage() {
        let search = ReaderSearch(document)
        XCTAssertFalse(search.find("an old bell buried in the sand").exact)
        XCTAssertEqual(matches("an old bell buried in the sand").first, "An old bell was lying in the sand")
        XCTAssertEqual(matches("purple elephants dancing"), [])
    }

    func testOnlyTheLastWordTypedMatchesLongerWords() {
        // "light" isn't the last word, so "lighthouse" doesn't count for it.
        XCTAssertEqual(matches("the light the"), [])
        XCTAssertEqual(matches("sand the light"), ["sand by the lighthouse"])
    }

    func testNothingRunsFromOneChapterIntoTheNext() {
        XCTAssertFalse(ReaderSearch(document).find("keeper chapter 2").exact)
        XCTAssertEqual(matches("chapter 2"), ["Chapter 2"])
    }

    func testEmptyAndOddQueriesFindNothing() {
        for query in ["", "  ", "?!", "\u{301}"] { XCTAssertEqual(matches(query), [], query) }
        let empty = ReaderDocument(book: document.book, chapters: [])
        XCTAssertEqual(ReaderSearch(empty).find("lamp").finds, [])
    }

    func testASearchReadBackFromItsFileFindsTheSame() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("deep/book.words"), document = document, search = ReaderSearch(document)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try search.data().write(to: file)
        XCTAssertEqual(ReaderSearch.wordCount(file), document.words.total)
        let again = try XCTUnwrap(ReaderSearch(file: file))
        for query in ["lamp room", "cafe", "an old bell buried in the sand", "purple elephants"] {
            XCTAssertEqual(search.find(query), again.find(query))
        }
        // One that wasn't written to the end is as good as none.
        try Data(contentsOf: file).dropLast().write(to: file)
        XCTAssertNil(ReaderSearch(file: file))
        XCTAssertNil(ReaderSearch.wordCount(folder.appendingPathComponent("missing.words")))
        let scan = folder.appendingPathComponent("scan.words")
        try ReaderSearch(ReaderDocument(book: document.book, chapters: [])).data().write(to: scan)
        XCTAssertEqual(ReaderSearch.wordCount(scan), 0)
        XCTAssertEqual(ReaderSearch(file: scan)?.find("lamp").finds, [])
    }

    func testTheFoundWordsAreMarkedInEachParagraphTheyTouch() throws {
        let find = try XCTUnwrap(ReaderSearch(document).find("lamp room").finds.first), words = document.words
        XCTAssertEqual(words.words(find.words, chapter: 0, block: 0), 7..<8)
        XCTAssertEqual(words.words(find.words, chapter: 0, block: 1), 0..<1)
        XCTAssertNil(words.words(find.words, chapter: 0, block: 3))
    }
}
