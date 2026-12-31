@testable import EnzignArchive
import UIKit
import XCTest

final class ReaderPassageTests: XCTestCase {
    @MainActor
    func testHighlightAppearsWhenWordRangesArriveAndFollowsOnlyOneWord() {
        let font = UIFont.systemFont(ofSize: 18)
        func passage(_ words: [NSRange], active: Int) -> ReaderPassage {
            ReaderPassage(text: "First second.", words: words, font: font, active: active,
                          dimRead: true, marked: false, tap: { _ in }, hold: { _ in }, read: { _ in }, annotate: {})
        }
        let view = UITextView(usingTextLayoutManager: false)
        let first = passage([], active: 0)
        let coordinator = first.makeCoordinator()
        first.update(view, coordinator: coordinator)
        let ranges = [NSRange(location: 0, length: 5), NSRange(location: 6, length: 6)]
        for index in ranges.indices {
            passage(ranges, active: index).update(view, coordinator: coordinator)
            var highlighted: [NSRange] = []
            let text = view.textStorage
            text.enumerateAttribute(.backgroundColor, in: NSRange(location: 0, length: text.length)) { value, range, _ in
                if value != nil { highlighted.append(range) }
            }
            XCTAssertEqual(highlighted, [ranges[index]])
        }
    }
}
