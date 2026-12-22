@testable import EnzignArchive
import EnzignCore
import XCTest

/** Files AVPlayer ends at once or can't read play from the server's conversion instead of skipping. */
@MainActor
final class UnplayableFileTests: XCTestCase {
    private static let seconds = 16

    func testATrackThatEndsAtOncePlaysConverted() async throws {
        // One second of a 16-second track stands in for a file AVPlayer calls finished.
        let result = try await play(InterruptedPlaybackTests.flac(seconds: 1), converted: InterruptedPlaybackTests.flac())
        XCTAssertFalse(result.failed)
        XCTAssertGreaterThan(result.position, Int64(Self.seconds - 1) * 1000)
        XCTAssertTrue(result.askedForConversion)
    }

    func testAnUnreadableTrackPlaysConverted() async throws {
        let result = try await play(Data(repeating: 0x55, count: 200_000), converted: InterruptedPlaybackTests.flac())
        XCTAssertFalse(result.failed)
        XCTAssertGreaterThan(result.position, Int64(Self.seconds - 1) * 1000)
    }

    /** The catalog can be wrong about the length, so a short conversion is a real end, not a loop. */
    func testATrackThatIsReallyShortEnds() async throws {
        let short = try InterruptedPlaybackTests.flac(seconds: 1)
        let result = try await play(short, converted: short)
        XCTAssertFalse(result.failed)
        XCTAssertTrue(result.askedForConversion)
        XCTAssertLessThan(result.position, 2000)
    }

    /** A saved place must survive the switch, including in the events the app saves it from. */
    func testAResumedTrackKeepsItsPlace() async throws {
        let result = try await play(Data(repeating: 0x55, count: 200_000), converted: InterruptedPlaybackTests.flac(), at: 8000)
        XCTAssertFalse(result.failed)
        XCTAssertGreaterThan(result.position, Int64(Self.seconds - 1) * 1000)
        XCTAssertGreaterThanOrEqual(result.earliest, 7900)
    }

    /** Playing for a while and then ending is a real end: don't play the track again. */
    func testATrackThatPlaysForAWhileIsNotRepeated() async throws {
        let result = try await play(InterruptedPlaybackTests.flac(seconds: 4), converted: InterruptedPlaybackTests.flac(), length: 60)
        XCTAssertFalse(result.failed)
        XCTAssertFalse(result.askedForConversion)
    }

    private struct Outcome {
        var position: Int64 = 0
        var earliest = Int64.max
        var failed = false
        var askedForConversion = false
    }

    private func play(_ body: Data, converted: Data, at start: Int64 = 0, length: Int = 16) async throws -> Outcome {
        let server = try FlakyMediaServer(body: body, converted: converted)
        try await server.start()
        let routes = ServerRoutes(
            record: try PairingRecord(remote: RemoteConnection(address: "synthetic-server", deviceKey: "synthetic-key")),
            tunnels: server,
            transports: RouteTransports(home: nil, homeProbe: nil, away: AppNetworking().loopbackTransport(timeout: 5)),
            unauthorized: {}
        )
        let loader = MediaLoader(routes: routes)
        let engine = PlaybackEngine()
        engine.loader = loader
        defer {
            engine.select(nil, at: 0)
            loader.close()
            server.stop()
        }
        let ended = expectation(description: "The track ended")
        var result = Outcome()
        engine.onEvent = { event in
            switch event {
            case let .time(now, _):
                result.position = now
                result.earliest = min(result.earliest, now)
            case .ended: ended.fulfill()
            case .failed:
                result.failed = true
                ended.fulfill()
            case .buffering: break
            }
        }
        engine.select(QueueItem(track: LibraryTrack(
            id: "odd", mediaUrl: "/api/v1/media/tracks/odd", title: "odd", durationMs: Int64(length) * 1000,
            codec: "flac", hasCover: false, chapters: []
        ), artist: nil, collection: nil), at: start)
        engine.play(at: 1)
        await fulfillment(of: [ended], timeout: 60)
        engine.onEvent = { _ in }
        result.askedForConversion = server.requests.contains { $0.path.hasSuffix("formats=mp4:aac") }
        return result
    }
}
