import AVFoundation
@testable import EnzignArchive
import EnzignCore
import XCTest

/** What played once plays again from this device (ADR 0024). */
@MainActor
final class SavedPlaybackTests: XCTestCase {
    private static let seconds = 12
    private var folder: URL!

    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: folder) }

    func testATrackPlaysAgainWithoutItsServer() async throws {
        let server = try FlakyMediaServer(body: try InterruptedPlaybackTests.flac(seconds: Self.seconds), tag: "\"first\"")
        try await server.start()
        try await play(server)
        XCTAssertFalse(server.requests.isEmpty)
        server.stop()
        let asked = server.requests.count
        try await play(server)
        XCTAssertEqual(server.requests.count, asked)
    }

    func testAnotherVersionPlaysFromTheServer() async throws {
        let audio = try InterruptedPlaybackTests.flac(seconds: Self.seconds)
        // The version from a moment ago is trusted until the server says otherwise.
        let saved = SavedAudio(folder: folder).track(path)
        saved.begin(TrackVersion(tag: "\"first\"", length: Int64(audio.count), type: "audio/flac"))
        let server = try FlakyMediaServer(body: audio, tag: "\"second\"")
        try await server.start()
        try await play(server)
        server.stop()
        XCTAssertEqual(SavedAudio(folder: folder).track(path).version?.tag, "\"second\"")
    }

    /** Several requests can be on their way when the file changes, and an item can be open twice, as on repeat. */
    func testAnItemNeverGoesOnInAnotherVersion() {
        let saved = SavedTracks(SavedAudio(folder: folder, spare: 0))
        let first = TrackVersion(tag: "\"first\"", length: 100, type: "audio/flac")
        let second = TrackVersion(tag: "\"second\"", length: 100, type: "audio/flac")
        let playing = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        let again = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        XCTAssertTrue(saved.follow(first, "/one", for: playing))
        saved.sending(first, "/one")
        XCTAssertFalse(saved.follow(second, "/one", for: playing))
        XCTAssertFalse(saved.follow(second, "/one", for: playing))
        XCTAssertNil(saved.version(playing))
        XCTAssertTrue(saved.follow(second, "/one", for: again))
        saved.sending(second, "/one")
        XCTAssertEqual(saved.version(again), second)
        // Late bytes of the old version don't count as the new one.
        saved.received(Data(repeating: 1, count: 100), at: 0, of: first, "/one")
        XCTAssertNil(saved.read(second, "/one", from: 0))
        saved.received(Data(repeating: 2, count: 100), at: 0, of: second, "/one")
        XCTAssertEqual(saved.read(second, "/one", from: 0), Data(repeating: 2, count: 100))
    }

    func testEachItemAsksWhetherAnOldTrackIsCurrent() {
        let old = Date().addingTimeInterval(-3600)
        let version = TrackVersion(tag: "\"first\"", length: 100, type: "audio/flac")
        SavedAudio(folder: folder, spare: 0, now: { old }).track("/one").begin(version)
        let saved = SavedTracks(SavedAudio(folder: folder, spare: 0))
        var answers: [(Bool?) -> Void] = []
        let check: SavedTracks.Check = { _, _, answer in answers.append(answer) }
        let playing = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        let next = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        var ready = 0
        XCTAssertTrue(saved.confirm("/one", for: playing, check: check) { ready += 1 })
        XCTAssertTrue(saved.confirm("/one", for: next, check: check) { ready += 1 })
        XCTAssertEqual(answers.count, 1)
        answers[0](nil)
        XCTAssertEqual(ready, 2)
        // Offline, the saved version plays, and the next item asks again.
        XCTAssertEqual(saved.version(playing), version)
        let later = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        XCTAssertTrue(saved.confirm("/one", for: later, check: check) { ready += 1 })
        answers[1](false)
        XCTAssertNil(saved.version(later))
        XCTAssertFalse(saved.confirm("/one", for: later, check: check) { ready += 1 })
        XCTAssertEqual(ready, 3)
    }

    private var path: String { MediaFormats.path("/api/v1/media/tracks/saved") }

    /** Plays the whole track with a new loader, as after the app restarts. */
    private func play(_ server: FlakyMediaServer) async throws {
        let routes = ServerRoutes(
            record: try PairingRecord(remote: RemoteConnection(address: "synthetic-server", deviceKey: "synthetic-key")),
            tunnels: server,
            transports: RouteTransports(home: nil, homeProbe: nil, away: AppNetworking().loopbackTransport(timeout: 5)),
            unauthorized: {}
        )
        let loader = MediaLoader(routes: routes, savedAudio: SavedAudio(folder: folder))
        let engine = PlaybackEngine()
        engine.loader = loader
        let ended = expectation(description: "The track ended")
        var position: Int64 = 0
        var failed = false
        engine.onEvent = { event in
            switch event {
            case let .time(now, _): position = now
            case .ended: ended.fulfill()
            case .failed:
                failed = true
                ended.fulfill()
            case .buffering: break
            }
        }
        engine.select(QueueItem(track: LibraryTrack(
            id: "saved", mediaUrl: "/api/v1/media/tracks/saved", title: "saved", durationMs: Int64(Self.seconds) * 1000,
            codec: "flac", hasCover: false, chapters: []
        ), artist: nil, collection: nil), at: 0)
        engine.play(at: 1)
        await fulfillment(of: [ended], timeout: 90)
        engine.onEvent = { _ in }
        engine.select(nil, at: 0)
        loader.close()
        XCTAssertFalse(failed)
        XCTAssertGreaterThan(position, Int64(Self.seconds - 1) * 1000)
    }
}
