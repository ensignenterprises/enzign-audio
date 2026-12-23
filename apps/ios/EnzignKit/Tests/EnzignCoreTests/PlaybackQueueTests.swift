import EnzignAPI
import EnzignCore
import XCTest

final class PlaybackQueueTests: XCTestCase {
    private func track(_ id: String, book: String? = nil) -> LibraryTrack {
        var track = LibraryTrack(
            id: id, mediaUrl: "/api/v1/media/tracks/\(id)", title: id, durationMs: 60000,
            codec: "mp3", hasCover: false, chapters: [.init(title: "Two", startMs: 5000, endMs: 10000)]
        )
        track.bookId = book
        return track
    }

    private func queue(shuffle: Bool = false) -> PlaybackQueue {
        PlaybackQueue(items: ["a", "b", "a"].map {
            QueueItem(track: track($0), artist: nil, collection: nil)
        }, start: 2, shuffle: shuffle, seed: 17)
    }

    func testEditingKeepsCurrentOccurrence() {
        var q = queue()
        q.move(from: 2, to: 1)
        XCTAssertEqual(q.current, 1)
        q.remove(at: 1)
        XCTAssertEqual(q.items.count, 3)
        q.remove(at: 0)
        XCTAssertEqual(q.current, 0)
        q.enqueue(track("c"), next: true)
        q.enqueue(track("d"), next: false)
        XCTAssertEqual(q.items.map(\.id), ["a", "c", "b", "d"])
        var shuffled = queue(shuffle: true)
        let before = shuffled.cues.map(\.title)
        shuffled.move(from: 0, to: 2)
        XCTAssertEqual(shuffled.current, 2)
        XCTAssertEqual(shuffled.cues.map(\.title), Array(before.dropFirst()) + [before[0]])
        XCTAssertFalse(shuffled.shuffled)
    }

    func testRepeatModes() {
        var q = queue()
        XCTAssertFalse(q.advance(repeating: .off, automatic: true))
        XCTAssertTrue(q.advance(repeating: .one, automatic: true))
        XCTAssertEqual(q.current, 2)
        XCTAssertFalse(q.advance(repeating: .one, automatic: false))
        XCTAssertTrue(q.advance(repeating: .all, automatic: true))
        XCTAssertEqual(q.current, 0)
        XCTAssertTrue(q.advance(repeating: .one, automatic: false))
        XCTAssertEqual(q.current, 1)
    }

    func testSleepCannotOverwriteTheNextBooksPosition() {
        let items = ["first", "second"].map {
            QueueItem(track: track($0, book: $0), artist: nil, collection: nil, bookId: $0)
        }
        var q = PlaybackQueue(items: items, start: 0)
        XCTAssertEqual(q.progressBookId, "first")
        XCTAssertTrue(q.advance(repeating: .off, automatic: true, sleeping: true))
        XCTAssertEqual(q.item.bookId, "second")
        XCTAssertNil(q.progressBookId)
        q.beginPlayback()
        XCTAssertEqual(q.progressBookId, "second")
    }

    func testHandoffInPlayOrder() throws {
        var q = queue(shuffle: true)
        XCTAssertTrue(q.advance())
        let state = try XCTUnwrap(q.snapshot(at: 42, rate: 1.5, repeating: .all))
        XCTAssertEqual(state.trackIds, q.cues.map(\.title))
        XCTAssertEqual(state.index, 1)
        XCTAssertEqual(state.repeatMode, .all)
        var saved = Components.Schemas.PlaybackQueue(snapshot: state, tracks: state.trackIds.map { track($0) })
        XCTAssertEqual(PlaybackQueue(saved: saved)?.item, q.item)
        saved.snapshot.index = -1
        XCTAssertNil(PlaybackQueue(saved: saved))
        saved.snapshot.index = 0
        saved.snapshot.playbackRate = .nan
        XCTAssertNil(PlaybackQueue(saved: saved))
        saved.snapshot.playbackRate = 1
        saved.snapshot.trackIds[0] = "other"
        XCTAssertNil(PlaybackQueue(saved: saved))
    }

    func testSpokenHandoffAndChapterBoundary() throws {
        let tracks = [track("a", book: "A"), track("b", book: "B")]
        let original = PlaybackQueue(items: tracks.map {
            QueueItem(track: $0, artist: nil, collection: nil, bookId: $0.bookId)
        }, start: 0)
        let state = try XCTUnwrap(original.snapshot(at: 1, rate: 1, repeating: .off))
        XCTAssertNil(state.bookId)
        XCTAssertEqual(state.mode, .spoken)
        var saved = Components.Schemas.PlaybackQueue(snapshot: state, tracks: tracks)
        var q = try XCTUnwrap(PlaybackQueue(saved: saved))
        XCTAssertEqual(q.nextChapter(after: 4999), 5000)
        XCTAssertNil(q.nextChapter(after: 5000))
        q.remove(at: 1)
        q.move(from: 0, to: 1)
        q.enqueue(track("c"), next: true)
        XCTAssertEqual(q, original)
        saved.tracks[1].bookId = nil
        XCTAssertNil(PlaybackQueue(saved: saved))
    }

    func testMusicGoesOnWithoutASongThatBecameAStory() throws {
        let songs = ["a", "tape", "b"].map { QueueItem(track: track($0), artist: nil, collection: nil) }
        var history = LocalPlaybackHistory()
        func play(_ items: [QueueItem], at index: Int) {
            let cursor = LocalPlaybackCursor(positionMs: 5000, rate: 1, repeating: .off, lastPlayedAt: nil)
            history.remember(LocalPlaybackQueue(queue: PlaybackQueue(items: items, start: index), cursor: cursor))
        }

        play(songs, at: 1)
        history.removeMusic("tape")
        XCTAssertEqual(history[.music]?.queue.items.map(\.id), ["a", "b"])
        XCTAssertEqual(history[.music]?.queue.item.id, "b")
        XCTAssertEqual(history[.music]?.cursor.positionMs, 0)

        play(Array(songs.prefix(2)), at: 1)
        history.removeMusic("tape")
        XCTAssertEqual(history[.music]?.queue.item.id, "a", "The last song leaves the one before it")

        play(songs, at: 0)
        history.removeMusic("tape")
        XCTAssertEqual(history[.music]?.cursor.positionMs, 5000, "Another song keeps its place")

        play([songs[1]], at: 0)
        history.removeMusic("tape")
        XCTAssertNil(history[.music])
    }
}
