import EnzignCore
import Foundation
import XCTest

final class StoryFolderProgressTests: XCTestCase {
    func testContinuationPrefersTheMostRecentUnfinishedStory() {
        let earlier = position("earlier", time: 1)
        let later = position("later", time: 2)
        let finished = position("finished", time: 3, finished: true)
        XCTAssertEqual(nextStoryIndex([nil, earlier, later, finished]), 2)
        XCTAssertEqual(nextStoryIndex([later, nil, earlier, finished]), 0)
        XCTAssertEqual(nextStoryIndex([nil, finished, nil]), 2)
        XCTAssertEqual(nextStoryIndex([nil, finished]), 0)
        XCTAssertEqual(nextStoryIndex([finished]), 0)
        XCTAssertEqual(nextStoryIndex([nil, nil]), 0)
        XCTAssertNil(nextStoryIndex([]))
    }

    func testStoriesInTheSameFolderShareOneCard() {
        let tale = LibraryStoryFolder(rootId: "root", path: "Tale", name: "Tale")
        let anotherRoot = LibraryStoryFolder(rootId: "other", path: "Tale", name: "Tale")
        let entries = [
            ShelfEntry(id: "part2", title: "Part 2", artist: nil, isBook: true, folder: tale),
            ShelfEntry(id: "standalone", title: "Standalone", artist: nil, isBook: true),
            ShelfEntry(id: "part10", title: "Part 10", artist: nil, isBook: true, folder: tale),
            ShelfEntry(id: "unrelated", title: "Other Part", artist: nil, isBook: true, folder: anotherRoot),
        ]
        XCTAssertEqual(storyCards(entries).map(\.id), ["story-folder/root/Tale", "book/standalone", "story-folder/other/Tale"])
    }

    func testPlaylistTreatsASpokenFileAsAnOrdinaryQueueItem() {
        let track = LibraryTrack(
            id: "part", mediaUrl: "/media/part", title: "Part", durationMs: 1000,
            codec: "aac", hasCover: false, chapters: [.init(title: "Opening", startMs: 0, endMs: 1000)], bookId: "story"
        )
        let playlistItem = QueueItem(track: track, artist: nil, collection: nil)
        let storyItem = QueueItem(track: track, artist: nil, collection: nil, bookId: track.bookId)
        XCTAssertNil(playlistItem.bookId)
        XCTAssertTrue(playlistItem.chapters.isEmpty)
        XCTAssertEqual(storyItem.bookId, "story")
        XCTAssertEqual(storyItem.chapters.count, 1)
    }

    private func position(_ id: String, time: TimeInterval, finished: Bool = false) -> BookPosition {
        BookPosition(bookId: id, partId: "\(id)-track", positionMs: 50, updatedAt: Date(timeIntervalSince1970: time), finished: finished)
    }
}
