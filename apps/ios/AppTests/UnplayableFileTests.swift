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

    private struct Outcome {
        var position: Int64 = 0
        var failed = false
        var askedForConversion = false
    }

    private func play(_ body: Data, converted: Data) async throws -> Outcome {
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
            case let .time(now, _): result.position = now
            case .ended: ended.fulfill()
            case .failed:
                result.failed = true
                ended.fulfill()
            case .buffering: break
            }
        }
        engine.select(QueueItem(track: LibraryTrack(
            id: "odd", mediaUrl: "/api/v1/media/tracks/odd", title: "odd", durationMs: Int64(Self.seconds) * 1000,
            codec: "flac", hasCover: false, chapters: []
        ), artist: nil, collection: nil), at: 0)
        engine.play(at: 1)
        await fulfillment(of: [ended], timeout: 60)
        engine.onEvent = { _ in }
        result.askedForConversion = server.requests.contains { $0.path.hasSuffix("formats=mp4:aac") }
        return result
    }
}
