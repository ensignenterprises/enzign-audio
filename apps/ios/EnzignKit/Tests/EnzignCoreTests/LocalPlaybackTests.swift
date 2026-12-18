import EnzignCore
import Foundation
import XCTest

final class LocalPlaybackTests: XCTestCase {
    func testLocalQueuesKeepShuffleOrderAndIndependentPositionsAcrossRelaunch() throws {
        let directory = try scratchDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let pairing = UUID()
        var store = LocalPlaybackStore(directory: directory, pairingID: pairing)
        var music = PlaybackQueue(items: (0..<503).map { item("song-\($0)") }, start: 13, shuffle: true, seed: 42)
        XCTAssertTrue(music.advance())
        let spoken = PlaybackQueue(items: [item("part-1", book: "story"), item("part-2", book: "story")], start: 1)
        var history = LocalPlaybackHistory()
        history.remember(entry(music, position: 1234, repeatMode: .all))
        history.remember(entry(spoken, position: 10_000, rate: 1.75, repeatMode: .one))
        try store.save(history)
        let checkpoint = entry(spoken, position: 12_000, rate: 1.5, repeatMode: .off).cursor
        try store.checkpoint(checkpoint)

        var reopened = LocalPlaybackStore(directory: directory, pairingID: pairing)
        let restored = reopened.load()
        XCTAssertEqual(restored.active, .spoken)
        XCTAssertEqual(restored.current?.queue, spoken)
        XCTAssertEqual(restored.current?.cursor, checkpoint)
        XCTAssertEqual(restored[.music]?.queue, music)
        XCTAssertEqual(restored[.music]?.queue.cues, music.cues)
        XCTAssertEqual(restored[.music]?.cursor.positionMs, 1234)
        XCTAssertEqual(restored[.music]?.cursor.repeating, .all)
        XCTAssertTrue(restored[.music]?.queue.shuffled == true)
        var otherProfile = LocalPlaybackStore(directory: directory, pairingID: UUID())
        XCTAssertNil(otherProfile.load().current)
    }

    func testPriorTrackCheckpointCannotOverwriteANewQueueSelection() throws {
        let directory = try scratchDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let pairing = UUID()
        var store = LocalPlaybackStore(directory: directory, pairingID: pairing)
        var history = LocalPlaybackHistory()
        let music = PlaybackQueue(items: [item("song")], start: 0)
        history.remember(entry(music, position: 0))
        try store.save(history)
        try store.checkpoint(entry(music, position: 42_000).cursor)

        let spoken = PlaybackQueue(items: [item("part", book: "book")], start: 0)
        history.remember(entry(spoken, position: 2500, rate: 1.5))
        try store.save(history)

        var reopened = LocalPlaybackStore(directory: directory, pairingID: pairing)
        XCTAssertEqual(reopened.load(), history)
    }

    func testCorruptSavedOrderIsRejected() throws {
        let queue = PlaybackQueue(items: [item("one"), item("two")], start: 0)
        let encoded = try JSONEncoder().encode(queue)
        var contents = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        contents["order"] = [0, 0]
        let corrupt = try JSONSerialization.data(withJSONObject: contents)
        XCTAssertThrowsError(try JSONDecoder().decode(PlaybackQueue.self, from: corrupt))
    }

    func testSpokenRewindRequiresFiveMinutesAwayAndStopsAtTheStart() {
        let now = Date(timeIntervalSince1970: 1000)
        var cursor = LocalPlaybackCursor(positionMs: 9000, rate: 1.5, repeating: .off, lastPlayedAt: now)
        XCTAssertEqual(cursor.resumePosition(for: .spoken, now: now.addingTimeInterval(299)), 9000)
        XCTAssertEqual(cursor.resumePosition(for: .spoken, now: now.addingTimeInterval(300)), 4000)
        XCTAssertEqual(cursor.resumePosition(for: .music, now: now.addingTimeInterval(500)), 9000)
        cursor.positionMs = 2500
        XCTAssertEqual(cursor.resumePosition(for: .spoken, now: now.addingTimeInterval(500)), 0)
        cursor.lastPlayedAt = nil
        XCTAssertEqual(cursor.resumePosition(for: .spoken, now: now.addingTimeInterval(500)), 2500)
    }

    func testMusicAttenuationIsClampedAndSpokenVolumeRemainsUnchanged() {
        XCTAssertEqual(item("song", gain: -6).playbackVolume, 0.5012, accuracy: 0.0001)
        XCTAssertEqual(item("quiet", gain: 2).playbackVolume, 1)
        XCTAssertEqual(item("extreme", gain: -60).playbackVolume, item("limit", gain: -24).playbackVolume)
        XCTAssertEqual(item("book", book: "story", gain: -10).playbackVolume, 1)
        XCTAssertEqual(item("unknown").playbackVolume, 1)
        XCTAssertEqual(item("invalid", gain: .nan).playbackVolume, 1)
    }

    func testRecoveryIsBoundedUntilThereHasBeenSustainedAudioProgress() {
        var retry = PlaybackRetry()
        XCTAssertEqual(retry.nextDelay(), .seconds(1))
        retry.advanced(by: 8000)
        XCTAssertEqual(retry.nextDelay(), .seconds(3))
        retry.advanced(by: 100)
        XCTAssertEqual(retry.nextDelay(), .seconds(7))
        XCTAssertNil(retry.nextDelay())

        retry = PlaybackRetry()
        XCTAssertEqual(retry.nextDelay(), .seconds(1))
        for _ in 0..<30 { retry.advanced(by: 500) }
        XCTAssertEqual(retry.nextDelay(), .seconds(1))
    }

    private func scratchDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }

    private func item(_ id: String, book: String? = nil, gain: Double? = nil) -> QueueItem {
        let track = LibraryTrack(
            id: id, mediaUrl: "/api/v1/media/tracks/\(id)", title: id,
            durationMs: 60_000, codec: "mp3", hasCover: false,
            chapters: [.init(title: "First chapter", startMs: 0, endMs: 10_000)], gainDb: gain
        )
        return QueueItem(track: track, artist: nil, collection: nil, bookId: book)
    }

    private func entry(_ queue: PlaybackQueue, position: Int64, rate: Float = 1, repeatMode: QueueRepeat = .off) -> LocalPlaybackQueue {
        LocalPlaybackQueue(queue: queue, cursor: LocalPlaybackCursor(
            positionMs: position, rate: rate, repeating: repeatMode, lastPlayedAt: Date(timeIntervalSince1970: 1000)
        ))
    }
}
