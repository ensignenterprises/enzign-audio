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
        let search = ReaderSearch(document)
        return search.find(query).finds.map { search.snippet($0).match }
    }

    func testAPhraseIsFoundAcrossALineBreakInEveryChapter() {
        let search = ReaderSearch(document), found = search.find("lamp room")
        XCTAssertTrue(found.exact)
        XCTAssertEqual(found.finds.map { document.words.position(ofWord: $0.word).chapter }, [0, 1])
        XCTAssertEqual(search.snippet(found.finds[0]), ReaderSnippet(
            before: "…were ninety-two steps to the ", match: "lamp room",
            after: ", and Mara didn’t count them. “Leave the CAFÉ open,” she said to the keeper."))
        XCTAssertEqual(search.snippet(found.finds[1]).before, "The ")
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

    func testTheFoundWordsAreMarkedInEachParagraphTheyTouch() throws {
        let find = try XCTUnwrap(ReaderSearch(document).find("lamp room").finds.first), words = document.words
        XCTAssertEqual(words.words(find.words, chapter: 0, block: 0), 7..<8)
        XCTAssertEqual(words.words(find.words, chapter: 0, block: 1), 0..<1)
        XCTAssertNil(words.words(find.words, chapter: 0, block: 3))
    }
}
