import XCTest
@testable import EnzignCore

final class ReaderPagingTests: XCTestCase {
    private let screen: CGFloat = 600

    private func rows(_ heights: [CGFloat], scrolled: CGFloat) -> [Int: CGRect] {
        var y = -scrolled
        var frames: [Int: CGRect] = [:]
        for (index, height) in heights.enumerated() {
            frames[index - 1] = CGRect(x: 0, y: y, width: 300, height: height)
            y += height
        }
        return frames
    }

    private func move(_ forward: Bool, _ frames: [Int: CGRect], last: Int) -> ReaderPageMove? {
        readerPageMove(forward: forward, frames: frames, height: screen, overlap: 30, lastBlock: last)
    }

    func testAPageKeepsALineInViewBothWays() {
        let heights: [CGFloat] = [50, 400, 400, 400, 400]
        XCTAssertEqual(move(true, rows(heights, scrolled: 0), last: 3), .scroll(block: 1, top: 450 - 570))
        XCTAssertEqual(move(false, rows(heights, scrolled: 700), last: 3), .scroll(block: 1, top: 450 - 700 + 570))
    }

    func testABlockLongerThanTheScreenIsReadInSeveralPages() {
        let heights: [CGFloat] = [50, 3000]
        XCTAssertEqual(move(true, rows(heights, scrolled: 800), last: 0), .scroll(block: 0, top: -750 - 570))
        XCTAssertEqual(move(true, rows(heights, scrolled: 2450), last: 0), .leaveChapter)
    }

    func testEdgesLeaveTheChapter() {
        let heights: [CGFloat] = [50, 400, 400]
        XCTAssertEqual(move(false, rows(heights, scrolled: 0), last: 1), .leaveChapter)
        XCTAssertEqual(move(true, rows(heights, scrolled: 300), last: 1), .leaveChapter)
        XCTAssertNotEqual(move(false, rows(heights, scrolled: 300), last: 1), .leaveChapter)
        XCTAssertNil(move(true, [:], last: 1))
    }

    func testABlockAsTallAsTheScreenIsNotTheAnchor() {
        XCTAssertEqual(move(true, rows([50, 600, 400], scrolled: 100), last: 1), .scroll(block: 1, top: 550 - 570))
    }

    func testABlockThatFillsTheScreenGivesWayToItsNeighbor() {
        let frames = rows([50, 600, 400], scrolled: 50)
        XCTAssertEqual(move(true, frames, last: 1), .align(block: 1, toTop: true))
        XCTAssertEqual(move(false, frames, last: 1), .align(block: -1, toTop: false))
    }

    func testPastTheChapterIsTheNextStartOrThePreviousEnd() {
        let book = ReaderBook(id: UUID(), title: "Synthetic", position: ReaderPosition(), lastOpened: .distantPast, sizeBytes: 0)
        let document = ReaderDocument(book: book, chapters: readerChapters("Chapter 1\nOnce upon a time.\nChapter 2\nThe end."))
        XCTAssertNil(document.pastChapter(0, forward: false))
        XCTAssertNil(document.pastChapter(1, forward: true))
        XCTAssertEqual(document.pastChapter(0, forward: true), document.words.position(chapter: 1, block: -1))
        XCTAssertEqual(document.pastChapter(1, forward: false), document.words.position(chapter: 0, block: 0, offset: 3))
    }

    func testKeepsTheSizeChosenBeforeTheSliderAndStaysReadableForOlderVersions() throws {
        var settings = try JSONDecoder().decode(ReaderSettings.self, from: Data(#"{"font":"serif","size":30}"#.utf8))
        XCTAssertEqual(settings.textSize, 30)
        settings.textSize = 48
        let saved = try JSONEncoder().encode(settings)
        XCTAssertEqual(try JSONDecoder().decode(ReaderSettings.self, from: saved).textSize, 48)
        XCTAssertTrue(String(decoding: saved, as: UTF8.self).contains(#""size":30"#))
    }
}
