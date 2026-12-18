@testable import EnzignArchive
import XCTest

final class StoryNavigationTests: XCTestCase {
    func testPairedResumeBarNeverUsesTheRootInsetAboveTheTabView() {
        XCTAssertEqual(PlaybackBarPlacement.resolve(paired: true, supportsAccessory: true), .accessory)
        XCTAssertEqual(PlaybackBarPlacement.resolve(paired: true, supportsAccessory: false), .insideTab)
        XCTAssertEqual(PlaybackBarPlacement.resolve(paired: false, supportsAccessory: true), .standalone)
    }

    func testOneBarFollowsTheOwnerWhenBothReaderAndMusicHaveProgress() {
        func source(visible: Bool = false, owns: Bool) -> PlaybackBarSource? {
            PlaybackBarSource.resolve(readerVisible: visible, hasReader: true, readerOwnsControls: owns, hasQueue: true)
        }
        XCTAssertEqual(source(owns: true), .reader)
        XCTAssertEqual(source(owns: false), .library)
        XCTAssertNil(source(visible: true, owns: true))
    }

    @MainActor
    func testReaderHasOneIndependentListRowAndRoute() {
        let rows = StoriesView.shortcuts
        XCTAssertEqual(rows.filter { $0.title == "Reader" }.map(\.route), [.reader])
        XCTAssertEqual(Set(rows.map(\.route)).count, rows.count)
        XCTAssertEqual(rows.map(\.route), [
            .reader, .audioFolders(true), .storyGroups(.authors), .storyGroups(.narrators), .storyGroups(.series),
        ])
    }
}
