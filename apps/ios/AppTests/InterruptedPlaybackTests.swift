import AVFoundation
@testable import EnzignArchive
import EnzignCore
import XCTest

@MainActor
final class InterruptedPlaybackTests: XCTestCase {
    private static let seconds = 16

    /** AVPlayer calls a FLAC finished when its requests keep failing; the queue must not advance. */
    func testAnOutageMidTrackDoesNotEndIt() async throws {
        let audio = try Self.flac()
        // Enough refusals to outlast the loader's own retries, so the engine has to reconnect too.
        let server = try FlakyMediaServer(body: audio, cutAt: audio.count / 3, refusals: 16)
        let engine = try await start(server)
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
        engine.select(try item("interrupted"), at: 0)
        engine.play(at: 1)
        await fulfillment(of: [ended], timeout: 150)
        XCTAssertFalse(failed)
        XCTAssertEqual(server.refusalsLeft, 0)
        XCTAssertGreaterThan(position, Int64(Self.seconds - 1) * 1000)
    }

    func testDownloadsTheNextTrackOnceWhileTheCurrentOnePlays() async throws {
        let server = try FlakyMediaServer(body: try Self.flac())
        let engine = try await start(server)
        let ended = expectation(description: "Both tracks ended")
        ended.expectedFulfillmentCount = 2
        let second = try item("second")
        var advanced = false
        engine.onEvent = { event in
            guard case .ended = event else { return }
            ended.fulfill()
            guard !advanced else { return }
            advanced = true
            engine.select(second, at: 0)
            engine.play(at: 1)
        }
        engine.select(try item("first"), at: 0)
        engine.prepareNext(second)
        engine.play(at: 1)
        await fulfillment(of: [ended], timeout: 90)
        engine.onEvent = { _ in }
        engine.pause()
        let requests = server.requests.filter { $0.path.contains("/second?") }
        XCTAssertEqual(requests.count, 1)
        XCTAssertNil(requests.first?.range)
    }

    /** With repeat-one the successor is the same track, and loading it must not hide the current item's gap. */
    func testAnotherItemsBytesDoNotHideAGap() {
        let failures = MediaFailures()
        let playing = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        let successor = AVURLAsset(url: URL(string: "enzign-media://media/one")!).resourceLoader
        failures.record(URLError(.networkConnectionLost), at: 500, for: playing)
        failures.recovered(0..<1000, for: successor)
        failures.recovered(0..<500, for: playing)
        XCTAssertNotNil(failures.error(for: playing))
        XCTAssertNil(failures.error(for: successor))
        failures.recovered(500..<501, for: playing)
        XCTAssertNil(failures.error(for: playing))
    }

    private func start(_ server: FlakyMediaServer) async throws -> PlaybackEngine {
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
        addTeardownBlock { @MainActor in
            engine.select(nil, at: 0)
            loader.close()
            server.stop()
        }
        return engine
    }

    private func item(_ id: String) throws -> QueueItem {
        QueueItem(track: LibraryTrack(
            id: id, mediaUrl: "/api/v1/media/tracks/\(id)", title: id, durationMs: Int64(Self.seconds) * 1000,
            codec: "flac", hasCover: false, chapters: []
        ), artist: nil, collection: nil)
    }

    /** Synthetic noise, so the encoded size follows time. */
    static func flac(seconds: Int = 16) throws -> Data {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".flac")
        defer { try? FileManager.default.removeItem(at: url) }
        let rate = 44100.0
        do {
            let file = try AVAudioFile(forWriting: url, settings: [
                AVFormatIDKey: kAudioFormatFLAC, AVSampleRateKey: rate, AVNumberOfChannelsKey: 1, AVLinearPCMBitDepthKey: 16,
            ])
            let frames = AVAudioFrameCount(rate)
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: frames))
            buffer.frameLength = frames
            let samples = try XCTUnwrap(buffer.floatChannelData)[0]
            for _ in 0..<seconds {
                for index in 0..<Int(frames) { samples[index] = Float.random(in: -0.05...0.05) }
                try file.write(from: buffer)
            }
        }
        return try Data(contentsOf: url)
    }
}
