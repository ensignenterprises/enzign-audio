import EnzignCore
import XCTest

final class LibraryBrowsingTests: XCTestCase {
    func testSpokenFoldersUseTheServerPartOrderAndSeparateSimilarPaths() {
        func part(_ title: String, book: String, folder: String, index: Int) -> LibrarySong {
            LibrarySong(
                track: LibraryTrack(
                    id: title, mediaUrl: "/media/test", title: title, durationMs: 1000,
                    codec: "aac", hasCover: false, chapters: [], bookId: book
                ),
                rootId: "root", folders: [folder], partIndex: index
            )
        }
        let songs = [
            part("Part 10", book: "one", folder: "Tale", index: 1),
            part("Other", book: "two", folder: "Tale2", index: 0),
            part("Part 2", book: "one", folder: "Tale", index: 0),
        ]
        XCTAssertEqual(AudioFolder(["root"]).children(in: songs), ["Tale", "Tale2"])
        XCTAssertEqual(AudioFolder(["root", "Tale"]).stories(in: songs).map { $0.map(\.title) }, [["Part 2", "Part 10"]])
        XCTAssertEqual(AudioFolder([]).stories(in: songs).map { $0.map(\.title) }, [["Part 2", "Part 10"], ["Other"]])
    }

    func testSpokenFolderUsesServerStoryOrderAcrossBooks() {
        func song(_ title: String, book: String, story: Int, part: Int = 0) -> LibrarySong {
            LibrarySong(
                track: LibraryTrack(
                    id: title, mediaUrl: "/media/test", title: title, durationMs: 1000,
                    codec: "aac", hasCover: false, chapters: [], collection: book, bookId: book
                ),
                rootId: "root", folders: ["Tale"], partIndex: part, folderStoryIndex: story
            )
        }
        let songs = [
            song("Part 10", book: "Part 10", story: 2),
            song("Opening, file 2", book: "Prologue", story: 0, part: 1),
            song("Part 2", book: "Part 2", story: 1),
            song("Opening, file 1", book: "Prologue", story: 0),
        ]
        XCTAssertEqual(
            AudioFolder(["root", "Tale"]).stories(in: songs).map { $0.map(\.title) },
            [["Opening, file 1", "Opening, file 2"], ["Part 2"], ["Part 10"]]
        )
    }

    func testStoryGroupsKeepServerDateOrder() {
        let books = [
            ShelfEntry(id: "1", title: "Z 12-31-2023", artist: "Writer", isBook: true),
            ShelfEntry(id: "2", title: "A 1-1-2024", artist: "Writer", isBook: true),
        ]
        XCTAssertEqual(StoryCredit.authors.groups(books).first?.entries.map(\.itemId), ["1", "2"])
    }

    func testStoryGroupsUseCreditsAndNumericSeriesOrder() {
        let books = [
            ShelfEntry(id: "3", title: "Conclusion", artist: "Writer", isBook: true, series: "Tale", seriesIndex: 10),
            ShelfEntry(id: "2", title: "Second", artist: "writer", isBook: true, narrator: "Reader", series: "Tale", seriesIndex: 2),
            ShelfEntry(id: "1", title: "Different Author", artist: "Other", isBook: true, series: "Tale", seriesIndex: 1),
        ]
        XCTAssertEqual(StoryCredit.authors.groups(books).last?.entries.map(\.itemId), ["2", "3"])
        XCTAssertEqual(StoryCredit.narrators.groups(books).first?.label, "Reader")
        XCTAssertEqual(StoryCredit.series.groups(books).count, 2)
        XCTAssertEqual(StoryCredit.series.groups(books).last?.entries.map(\.itemId), ["2", "3"])
    }

    func testTrackSearchCanMatchAnEmbeddedChapter() {
        let track = LibraryTrack(
            id: "p", mediaUrl: "/media/test", title: "Part", durationMs: 1000,
            codec: "aac", hasCover: false, chapters: [.init(title: "A Moonlit Shore", startMs: 0, endMs: 1000)]
        )
        XCTAssertTrue(track.matchesLibraryDetail(" MOONLIT "))
        XCTAssertFalse(track.matchesLibraryDetail("sunrise"))
    }
}
