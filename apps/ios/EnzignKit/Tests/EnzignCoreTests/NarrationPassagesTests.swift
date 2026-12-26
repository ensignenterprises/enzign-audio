import XCTest
@testable import EnzignCore

final class NarrationPassagesTests: XCTestCase {
    func testPrintedLinesBecomeParagraphs() {
        let passages = passages([
            "It was a cold morning and the bell rang over the whole",
            "town while Mary walked to the station with her two",
            "brothers. She had not slept.",
            "“Is it late?” she asked them, and nobody answered her at",
            "all.",
        ])
        XCTAssertEqual(passages.map(\.text), [
            "Chapter One",
            "It was a cold morning and the bell rang over the whole town while Mary walked to the station with her two brothers. She had not slept.",
            "“Is it late?” she asked them, and nobody answered her at all.",
        ])
        XCTAssertEqual(passages.map(\.endsSection), [true, false, true])
        let mary = (passages[1].text as NSString).range(of: "Mary").location
        XCTAssertEqual(passages[1].place(mary), ReaderPosition(chapter: 0, block: 1, offset: 2))
    }

    func testWordsAndSentencesContinueOverALineOrPageBreak() {
        let passages = passages([
            "It was a cold morning and the bell rang over the beau-",
            "tiful town while Mary walked along the road and over the",
            "",
            "12",
            "",
            "bridge to the old station by the river, where she waited",
            "for the train.",
        ])
        XCTAssertEqual(passages[1].text, "It was a cold morning and the bell rang over the beautiful town while Mary walked " +
            "along the road and over the bridge to the old station by the river, where she waited for the train.")
    }

    func testParagraphsHeadingsAndListsStayApart() {
        let sentence = "It was a cold morning and the bell rang over the whole town while Mary walked to the station."
        let paragraph = [String](repeating: sentence, count: 4).joined(separator: " ")
        let epub = ["A New Day", paragraph, "“No,” she said.", paragraph, "Apples", "Pears", "1. First things first"]
        XCTAssertEqual(passages(epub).dropFirst().map(\.text), epub)
    }

    func testAParagraphThatTheImporterDividedIsReadAsOne() {
        let words = [String](repeating: "The bell rang over the town and nobody came to look for it at all", count: 20)
        let text = words.joined(separator: " ") + "."
        let chapters = readerChapters("Chapter 1\n" + text)
        XCTAssertGreaterThan(chapters[0].blocks.count, 1)
        let index = ReaderWordIndex(chapters: chapters)
        XCTAssertEqual(index.passage(at: ReaderPosition(chapter: 0, block: 0)).text, text)
    }

    func testAFileWithoutPunctuationIsNotOnePassage() {
        let lines = [String](repeating: "the bell rang over the town and nobody came to look for it", count: 1000)
        XCTAssertGreaterThan(passages(lines).count, 2)
    }

    func testSkippingGoesToTheNextSentenceAndNotTheNextLine() {
        let book = ReaderWordIndex(chapters: [ReaderChapter(title: "Chapter One", blocks: [
            "It was a cold morning and the bell rang over the whole",
            "town while Mary walked. She had not slept since the",
            "storm, and it was late.",
            "Then the train came.",
        ])])
        let slept = book.skipSentence(at: book.position(chapter: 0, block: 0), forward: true)
        XCTAssertEqual(slept, book.position(chapter: 0, block: 1, offset: 4))
        XCTAssertEqual(book.skipSentence(at: slept, forward: true), book.position(chapter: 0, block: 3))
        let storm = book.position(chapter: 0, block: 2, offset: 2)
        XCTAssertEqual(book.skipSentence(at: storm, forward: false), slept)
        XCTAssertEqual(book.skipSentence(at: slept, forward: false), book.position(chapter: 0, block: 0))
    }

    private func passages(_ blocks: [String]) -> [NarrationPassage] {
        let index = ReaderWordIndex(chapters: [ReaderChapter(title: "Chapter One", blocks: blocks)])
        var result: [NarrationPassage] = []
        var next: ReaderPosition? = ReaderPosition(chapter: 0, block: -1)
        while let at = next {
            let passage = index.passage(at: at)
            result.append(passage)
            next = passage.next
        }
        return result
    }
}
