@testable import EnzignCore
import Foundation
import XCTest

final class BookPoseTests: XCTestCase {
    private let phone = CGSize(width: 390, height: 800)
    private let spine = ShelfSpot(frame: CGRect(x: 40, y: 300, width: 38, height: 178), faceOut: false)

    private func corner(_ stage: BookStage, _ face: BookFace, _ time: Double, _ u: Double, _ v: Double) -> CGPoint {
        stage.project(face, stage.pose(time)).map(u, v)
    }

    func testTheFrontOfTheCoverIsNeverDrawnOnceItHasTurnedOver() {
        let stage = BookStage(size: phone, spot: spine)
        var turned = false
        for step in 0...200 {
            let pose = stage.pose(Double(step) / 200)
            let front = stage.project(.cover, pose).facesReader
            let inside = stage.project(.inside, pose).facesReader
            XCTAssertFalse(front && inside, "Both sides at once at \(step)")
            if inside { turned = true }
            if turned { XCTAssertFalse(front, "The title shows through at \(step)") }
        }
        XCTAssertTrue(turned)
        // The lining reads the right way round: its hinge side is on the right.
        XCTAssertLessThan(corner(stage, .inside, 1, 0, 0).x, corner(stage, .inside, 1, stage.cover.width, 0).x)
    }

    func testABookLeavesFromExactlyWhereItStood() {
        let stage = BookStage(size: phone, spot: spine)
        let top = corner(stage, .spine, 0, 0, 0)
        let bottom = corner(stage, .spine, 0, stage.thickness, stage.cover.height)
        XCTAssertEqual(top.x, 40, accuracy: 0.1)
        XCTAssertEqual(top.y, 300, accuracy: 0.1)
        XCTAssertEqual(bottom.x, 78, accuracy: 0.1)
        XCTAssertEqual(bottom.y, 478, accuracy: 0.1)
        let leaning = BookStage(size: phone, spot: ShelfSpot(frame: spine.frame, faceOut: false, lean: -6.5))
        let foot = corner(leaning, .spine, 0, 0, leaning.cover.height)
        XCTAssertEqual(foot.x, 40, accuracy: 0.1)
        XCTAssertEqual(foot.y, 478, accuracy: 0.1)
    }

    func testTheOpenBookFitsSmallAndLargeScreens() {
        for size in [CGSize(width: 320, height: 480), phone, CGSize(width: 800, height: 360), CGSize(width: 1366, height: 900)] {
            let stage = BookStage(size: size, spot: nil)
            let left = corner(stage, .inside, 1, 0, 0)
            let right = corner(stage, .back, 1, stage.cover.width, stage.cover.height)
            XCTAssertTrue(left.x >= 0 && left.y >= 0, "\(size)")
            XCTAssertTrue(right.x <= size.width && right.y <= size.height, "\(size)")
        }
    }

    func testOnlyTheBookItselfCatchesATapWhileItMoves() {
        let stage = BookStage(size: phone, spot: spine)
        let middle = CGPoint(x: 195, y: stage.centerY), onSpine = CGPoint(x: 59, y: 390)
        XCTAssertTrue(stage.holds(onSpine, stage.pose(0)))
        // Where the open book will lie, but it isn't there yet.
        XCTAssertFalse(stage.holds(CGPoint(x: 280, y: stage.centerY), stage.pose(0.1)))
        XCTAssertTrue(stage.holds(middle, stage.pose(1)))
        XCTAssertTrue(stage.holds(CGPoint(x: 60, y: stage.centerY), stage.pose(1)))
        XCTAssertFalse(stage.holds(CGPoint(x: 195, y: 700), stage.pose(1)))
    }

    func testAnAbsurdPartNumberIsPartOfTheName() {
        XCTAssertNil(readerSeries("Vol. 07 — Saga - Part 2147483647")?.part)
        XCTAssertNil(readerSeries("Vol. 07 — Saga - Part 99999999999999999999")?.part)
    }

    func testBothPartsOfAVolumeStayInTheirSet() throws {
        let titles = ["Vol. 07 — Synthetic Lectures - Part 2 of 2", "Vol. 08 — Synthetic Lectures",
                      "Vol. 07 — Synthetic Lectures - Part 1 of 2"]
        let shelves = readerShelves(titles.map(book))
        XCTAssertEqual(shelves.map(\.title), ["Synthetic Lectures"])
        let shelf = try XCTUnwrap(shelves.first)
        XCTAssertEqual(shelf.books.map(\.volume), [7, 7, 8])
        XCTAssertEqual(shelf.books.map(\.part), [1, 2, nil])
        // On its own, a part is still the number in a series.
        XCTAssertEqual(readerSeries("Saga, Part 2"), ReaderSeries(name: "Saga", volume: 2))
    }

    func testOnlyTheTwoOriginalsGetPhotographedCovers() {
        XCTAssertEqual(ReaderOriginal(name: "Journal of Discourses"), .journalOfDiscourses)
        XCTAssertEqual(ReaderOriginal(name: "The Book of Mormon: Another Testament"), .bookOfMormon)
        XCTAssertNil(ReaderOriginal(name: "Book of Mormon Stories"))
    }

    func testShelvesHoldEveryBookAndStayWithinTheirWidth() {
        let books = (1...40).map { ReaderSpine(book("Saga, Volume \($0)")) }
        let rows = readerShelfRows(books, available: 300)
        XCTAssertEqual(rows.flatMap { $0 }, books)
        XCTAssertTrue(rows.allSatisfy { row in row.reduce(0) { $0 + readerSpineWidth($1) + 1 } <= 300 })
        XCTAssertEqual(readerRomanNumeral(26), "XXVI")
    }

    private func book(_ title: String) -> ReaderBook {
        ReaderBook(id: UUID(), title: title, position: ReaderPosition(), lastOpened: .distantPast)
    }
}
