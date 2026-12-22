@testable import EnzignCore
import Foundation
import XCTest

@MainActor
final class VoiceCleanupTests: XCTestCase {
    private let player = FakeStoryPlayer()
    private let server = FakeVoiceServer()
    private let voices = CleanVoices(store: MemoryKeyValues(), pairingKey: "pairing")

    private func cleanup() -> VoiceCleanup {
        let server = server
        return VoiceCleanup(
            player: player, voices: voices,
            server: VoiceServer(cleansVoices: { true }, prepare: { try await server.prepare($0, $1) }),
            retryDelay: .milliseconds(1)
        )
    }

    func testAPlayingStoryPausesAndGoesOnCleanedAFewSecondsEarlier() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(cleanup.preparing, "book")
        await server.answer(.success(false))
        XCTAssertFalse(cleanup.isOn("book"))
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(server.positions, [57000, 57000])
        XCTAssertEqual(player.reloads, [57000])
        XCTAssertTrue(player.isPlaying)
        XCTAssertTrue(cleanup.isOn("book"))
    }

    func testKeepListeningSwitchesWhereTheListenerIs() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        await until { self.server.waiting }
        cleanup.keepListening()
        player.positionMs = 68000
        // Ten seconds went by, so the answer is about the wrong place.
        await server.answer(.success(true))
        await until { self.server.positions.count == 2 }
        XCTAssertEqual(player.reloads, [])
        player.positionMs = 68500
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(server.positions, [57000, 68000])
        XCTAssertEqual(player.reloads, [68500])
        XCTAssertTrue(player.isPlaying)
    }

    func testAPausedStoryStaysPausedInPlace() async {
        player.isPlaying = false
        let cleanup = cleanup()
        cleanup.turnOn()
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(player.reloads, [60000])
        XCTAssertFalse(player.isPlaying)
    }

    func testCancellingGoesOnWithTheOriginal() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        await until { self.server.waiting }
        cleanup.turnOff()
        await server.answer(.success(true))
        await Task.yield()
        XCTAssertNil(cleanup.preparing)
        XCTAssertTrue(player.isPlaying)
        XCTAssertFalse(cleanup.isOn("book"))
        XCTAssertEqual(player.reloads, [])
    }

    func testTurningItOffReturnsToTheOriginalInPlace() {
        voices.set("book", clean: true)
        let cleanup = cleanup()
        cleanup.turnOff()
        XCTAssertFalse(cleanup.isOn("book"))
        XCTAssertEqual(player.reloads, [60000])
    }

    func testAFailingServerLeavesTheOriginalPlaying() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        for _ in 0..<3 { await server.answer(.failure(URLError(.timedOut))) }
        await until { cleanup.preparing == nil }
        XCTAssertEqual(cleanup.failed, "book")
        XCTAssertFalse(cleanup.isOn("book"))
        XCTAssertTrue(player.isPlaying)
    }

    func testAnotherStoryIsNotTouched() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        await until { self.server.waiting }
        player.story = ("other", "part")
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertFalse(cleanup.isOn("book") || cleanup.isOn("other"))
        XCTAssertEqual(player.reloads, [])
        XCTAssertNil(cleanup.failed)
    }

    func testOnlyAServerWithTheCapabilityOffersIt() async {
        let without = VoiceCleanup(
            player: player, voices: voices, server: VoiceServer(cleansVoices: { false }, prepare: { _, _ in false })
        )
        await without.checkAvailability()
        XCTAssertFalse(without.available)
        let with = cleanup()
        await with.checkAvailability()
        XCTAssertTrue(with.available)
    }

    func testMediaPathAsksForTheCleanedVoice() throws {
        let clean = MediaFormats.path("/api/v1/media/tracks/part", cleanVoice: true)
        XCTAssertTrue(clean.contains("voice=clean"))
        XCTAssertTrue(clean.contains("formats="))
        XCTAssertNoThrow(try PairedOrigin.mediaURL(clean))
        XCTAssertFalse(MediaFormats.path(clean, cleanVoice: false).contains("voice"))
    }

    private func until(_ condition: () -> Bool) async {
        while !condition() { await Task.yield() }
    }
}

@MainActor
private final class FakeStoryPlayer: StoryPlayer {
    var story: (book: String, part: String)? = ("book", "part")
    var positionMs: Int64 = 60000
    var isPlaying = true
    private(set) var reloads: [Int64] = []

    nonisolated init() {}
    func togglePlay() { isPlaying.toggle() }
    func reload(at positionMs: Int64) {
        reloads.append(positionMs)
        self.positionMs = positionMs
    }
}

/** Holds each request until the test answers it. */
@MainActor
private final class FakeVoiceServer {
    private(set) var positions: [Int64] = []
    private var pending: CheckedContinuation<Bool, Error>?
    var waiting: Bool { pending != nil }

    nonisolated init() {}

    func prepare(_: String, _ positionMs: Int64) async throws -> Bool {
        positions.append(positionMs)
        return try await withCheckedThrowingContinuation { pending = $0 }
    }

    func answer(_ result: Result<Bool, Error>) async {
        while pending == nil { await Task.yield() }
        let request = pending
        pending = nil
        request?.resume(with: result)
    }
}
