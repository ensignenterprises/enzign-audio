import EnzignCore
import Foundation
import XCTest

final class ReaderListeningTests: XCTestCase {
    func testDefaultNaturalVoiceAndExplicitOverride() {
        let voices = ["system", "kokoro:am_michael", "kokoro:af_heart"]
        XCTAssertEqual(ReaderListening.preferred(in: voices, saved: nil), "kokoro:af_heart")
        XCTAssertEqual(ReaderListening.preferred(in: voices, saved: "system"), "system")
        XCTAssertEqual(ReaderListening.preferred(in: ["system"], saved: "missing"), "system")
        XCTAssertNil(ReaderListening.preferred(in: [], saved: nil))
    }

    func testContinueListeningPicksLatestUnfinishedAndKeepsItsWord() {
        func book(_ name: String, _ date: Date, _ percent: Int) -> ReaderBook {
            ReaderBook(id: UUID(), title: name, position: ReaderPosition(offset: 8, percent: percent), lastOpened: date)
        }
        let next = book("Next", Date(timeIntervalSince1970: 2), 70)
        let books = [book("Done", Date(), 100), book("Older", Date(timeIntervalSince1970: 1), 50),
                     book("New", .distantPast, 0), next]
        XCTAssertEqual(ReaderListening.recent(books), [next, books[1]])
    }
}
