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
        let cleanup = VoiceCleanup(
            player: player, voices: voices,
            server: VoiceServer(cleansVoices: { true }, prepare: { try await server.prepare($0, $1) }),
            retryDelay: .milliseconds(1)
        )
        player.cleanup = cleanup
        return cleanup
    }

    func testAPlayingStoryPausesAndGoesOnCleanedAFewSecondsEarlier() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(cleanup.preparing, "book")
        XCTAssertTrue(player.running)
        await server.answer(.success(false))
        XCTAssertFalse(cleanup.isOn("book"))
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(server.positions, [57000, 57000])
        XCTAssertEqual(player.reloads, [57000])
        XCTAssertTrue(player.isPlaying)
        XCTAssertFalse(player.running)
        XCTAssertTrue(cleanup.isOn("book"))
    }

    func testPausingAgainAfterKeepListeningIsUpToTheListener() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        await until { self.server.waiting }
        cleanup.keepListening()
        player.positionMs = 60500
        player.togglePlay()
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(player.reloads, [60500])
        XCTAssertFalse(player.isPlaying)
    }

    func testTurningOffAppliesToTheStoryBeingPlayed() async {
        voices.set("other", clean: true)
        let cleanup = cleanup()
        cleanup.turnOn()
        await until { self.server.waiting }
        player.story = ("other", "part")
        cleanup.turnOff()
        XCTAssertFalse(cleanup.isOn("other"))
        XCTAssertEqual(player.reloads, [60000])
        XCTAssertFalse(player.isPlaying)
        await server.answer(.success(true))
        await until { cleanup.preparing == nil }
        XCTAssertFalse(cleanup.isOn("book"))
    }

    func testARefusalEndsTheWaitAtOnce() async {
        let cleanup = cleanup()
        cleanup.turnOn()
        await server.answer(.success(false))
        await server.answer(.failure(VoiceRefused()))
        await until { cleanup.preparing == nil }
        XCTAssertEqual(cleanup.failed, "book")
        XCTAssertTrue(player.isPlaying)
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

    func testASavedChoiceCanBeTurnedOffWithoutAConnection() async {
        voices.set("book", clean: true)
        let server = VoiceServer(cleansVoices: { throw URLError(.notConnectedToInternet) }, prepare: { _, _ in false })
        let cleanup = VoiceCleanup(player: player, voices: voices, server: server)
        await cleanup.checkAvailability()
        XCTAssertTrue(cleanup.canToggle("book"))
        XCTAssertFalse(cleanup.canToggle("other"))
        cleanup.turnOff()
        XCTAssertFalse(cleanup.canToggle("book"))
        XCTAssertFalse(voices.contains("book"))
        XCTAssertEqual(player.reloads, [60000])
        XCTAssertTrue(player.isPlaying)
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

    func testAFailedCleanVoiceCanReopenOnlyACompleteDownloadedPart() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let folder = DownloadFolder(root)
        let path = MediaFormats.path("/api/v1/media/tracks/part")
        var part = SavedTrack(id: "part", title: "Part", path: path)
        let book = SavedCollection(kind: .book, itemId: "book", title: "Story", artist: nil, tracks: [part.id])
        var library = SavedLibrary()
        library.keep(book, wanted: [part])
        try folder.save(library, revision: 1)
        voices.set("book", clean: true)
        let clean = MediaFormats.path(path, cleanVoice: voices.contains("book"))
        XCTAssertNil(folder.originalForCleanVoice(clean))

        let bytes = Data([0, 1, 2, 3])
        let file = folder.audio(part.id)
        try folder.makeFolder(file.deletingLastPathComponent())
        try bytes.write(to: file)
        part.state = .done
        part.bytes = Int64(bytes.count)
        library.update(part)
        try folder.save(library, revision: 2)
        let reopened = DownloadFolder(root)
        XCTAssertNil(reopened.media(clean))
        let original = try XCTUnwrap(reopened.originalForCleanVoice(clean))
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(reopened.media(original)?.file)), bytes)
        XCTAssertNil(reopened.originalForCleanVoice(original))
        XCTAssertTrue(voices.contains("book"))
        try Data([0]).write(to: file)
        XCTAssertNil(reopened.originalForCleanVoice(clean))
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
    weak var cleanup: VoiceCleanup?
    private(set) var running = false
    func togglePlay() {
        isPlaying.toggle()
        if isPlaying { cleanup?.playbackStarted() }
    }
    func keepRunning(_ on: Bool) { running = on }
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
