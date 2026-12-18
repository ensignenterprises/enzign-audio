import EnzignAPI
import EnzignCore
import Foundation
import XCTest

final class StoryFolderProgressTests: XCTestCase {
    func testSeriesResumesInOrderWithoutRepeatingFinishedVolumes() {
        let ids = ["one", "two", "three", "four", "four"]
        let saved = ["one": position("one", time: 1), "two": position("two", time: 2),
                     "three": position("three", time: 3, finished: true)]
        XCTAssertEqual(seriesPlaybackOrder(ids, positions: saved), ["two", "four"])
        XCTAssertEqual(seriesPlaybackOrder(ids, positions: [:]), ["one", "two", "three", "four"])
        XCTAssertEqual(seriesPlaybackOrder(["three"], positions: saved), ["three"])
    }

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

    func testEnteringTheNextStoryResumesItsSavedFileAndOffset() {
        let stories = [story("first", ["one"]), story("next", ["two", "three"]), story("finished", ["four"])]
        let positions = [
            "next": BookPosition(bookId: "next", partId: "three", positionMs: 1_800_000, updatedAt: .distantPast, rate: 1.25),
            "finished": BookPosition(bookId: "finished", partId: "four", positionMs: 1_800_000, updatedAt: .distantPast, finished: true),
        ]
        var queue = PlaybackQueue.storyFolder(stories, start: 0, positions: positions).queue
        XCTAssertEqual(queue.upcomingDurationMs, 5_400_000)
        XCTAssertTrue(queue.advance())
        XCTAssertEqual(queue.resumeStory(enteringFrom: "first"), 1_800_000)
        XCTAssertEqual(queue.item.id, "three")
        XCTAssertEqual(queue.resumeStory(enteringFrom: "next"), 0)
        XCTAssertTrue(queue.advance())
        XCTAssertEqual(queue.resumeStory(enteringFrom: "next"), 0)
        XCTAssertEqual(queue.item.id, "four")

        let selected = PlaybackQueue.storyFolder(stories, start: 1, positions: positions)
        XCTAssertEqual(selected.queue.item.id, "three")
        XCTAssertEqual(selected.positionMs, 1_800_000)
        XCTAssertEqual(selected.rate, 1.25)
    }

    func testStorySearchKeepsPlaybackIndexAndFolderContinuation() {
        let stories = [story("First", ["one"]), story("Second", ["two"]), story("Third", ["Moonlit Shore"])]
        let matches = stories.enumerated().filter { $0.element.matchesStoryDetail(" MOONLIT ") }
        XCTAssertEqual(matches.map(\.offset), [2])
        let selected = PlaybackQueue.storyFolder(stories, start: matches[0].offset, positions: [:])
        XCTAssertEqual(selected.queue.item.chapters.first?.title, "Moonlit Shore")
        XCTAssertEqual(nextStoryIndex([position("First", time: 1), nil, nil]), 0)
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

    private func story(_ id: String, _ parts: [String]) -> Components.Schemas.LibraryBookDetail {
        .init(
            book: .init(id: id, title: id, partCount: parts.count, durationMs: 3_600_000, hasCover: false),
            parts: parts.map { part in
                LibraryTrack(
                    id: part, mediaUrl: "/media/test", title: "File", durationMs: 3_600_000,
                    codec: "aac", hasCover: false, chapters: [.init(title: part, startMs: 0, endMs: 1000)]
                )
            }
        )
    }

    private func position(_ id: String, time: TimeInterval, finished: Bool = false) -> BookPosition {
        BookPosition(bookId: id, partId: "\(id)-track", positionMs: 50, updatedAt: Date(timeIntervalSince1970: time), finished: finished)
    }
}
