import EnzignAPI
@testable import EnzignCore
import XCTest

@MainActor
final class SongWaveTests: XCTestCase {
    private nonisolated static let length: Int64 = 150_000

    /** Two and a half minutes: quiet, then loud, then silent, with the server's two seconds of overlap. */
    private func answer(_ start: Int64) -> Components.Schemas.TrackWaveform {
        let from = max(0, start - 2000)
        let levels = stride(from: from, to: min(start + 62_000, Self.length), by: 50).map { at in
            at < 60_000 ? 100 : at < 120_000 ? 200 : 0
        }
        return .init(startMs: from, intervalMs: 50, levels: levels)
    }

    func testStartsWithTheMinuteBeingHeardAndMeasuresEachMinuteOnce() async {
        let wave = SongWave()
        var asked: [Int64] = []
        await wave.load(durationMs: Self.length, from: 65_000) { asked.append($0); return self.answer($0) }
        await wave.load(durationMs: Self.length, from: 0) { asked.append($0); return self.answer($0) }
        XCTAssertEqual(asked, [60_000, 120_000, 0])
    }

    func testAlignsOverlappingMinutesAndNeverInventsSound() async throws {
        let wave = SongWave()
        await wave.load(durationMs: Self.length, from: 0) { self.answer($0) }
        XCTAssertEqual(try XCTUnwrap(wave.level(at: 59_900)), 100 / 255, accuracy: 0.001)
        XCTAssertEqual(try XCTUnwrap(wave.level(at: 59_975)), 150 / 255, accuracy: 0.001)
        XCTAssertEqual(try XCTUnwrap(wave.level(at: 60_000)), 200 / 255, accuracy: 0.001)
        XCTAssertNil(wave.level(at: -1))
        XCTAssertNil(wave.level(at: Self.length))
    }

    func testBarsFollowTheSongsOwnLoudness() async throws {
        let wave = SongWave()
        XCTAssertEqual(wave.heights(durationMs: Self.length, count: 5), [nil, nil, nil, nil, nil])
        await wave.load(durationMs: Self.length, from: 0) { self.answer($0) }
        let bars = try wave.heights(durationMs: Self.length, count: 5).map { try XCTUnwrap($0) }
        XCTAssertEqual(bars[2], 1, accuracy: 0.001)
        XCTAssertTrue((0.2...0.6).contains(bars[0]), "\(bars[0])")
        XCTAssertEqual(bars[4], 0, accuracy: 0.001)
    }

    func testASilentSongIsFlat() async {
        let wave = SongWave()
        await wave.load(durationMs: 1000, from: 0) { _ in .init(startMs: 0, intervalMs: 50, levels: Array(repeating: 0, count: 20)) }
        XCTAssertEqual(wave.heights(durationMs: 1000, count: 2), [0, 0])
        XCTAssertEqual(wave.pulse(at: 500), 0)
    }

    func testABusyServerIsAskedAgainAndOneThatCannotMeasureGivesUp() async {
        var tries = 0
        let busy = SongWave(retry: .milliseconds(1))
        await busy.load(durationMs: 30_000, from: 0) { start in
            tries += 1
            return tries < 2 ? nil : self.answer(start)
        }
        XCTAssertFalse(busy.unavailable)
        XCTAssertEqual(tries, 2)

        let refused = SongWave(retry: .milliseconds(1))
        await refused.load(durationMs: 30_000, from: 0) { _ in nil }
        XCTAssertTrue(refused.unavailable)

        let mistimed = SongWave(retry: .milliseconds(1))
        await mistimed.load(durationMs: 30_000, from: 0) { _ in .init(startMs: 60_000, intervalMs: 50, levels: [255]) }
        XCTAssertTrue(mistimed.unavailable)
        XCTAssertNil(mistimed.level(at: 0))
    }

    func testOneDamagedMinuteDoesNotCostTheOthers() async throws {
        let wave = SongWave(retry: .milliseconds(1))
        var asked: [Int64] = []
        await wave.load(durationMs: Self.length, from: 60_000) { start in
            asked.append(start)
            return start == 60_000 ? nil : self.answer(start)
        }
        XCTAssertEqual(asked, [60_000, 120_000, 0, 60_000, 60_000])
        XCTAssertFalse(wave.unavailable)
        XCTAssertEqual(try XCTUnwrap(wave.level(at: 30_000)), 100 / 255, accuracy: 0.001)
        XCTAssertNil(wave.level(at: 90_000))
    }

    func testAServerThatCannotMeasureIsNotAskedForEveryMinute() async {
        let wave = SongWave(retry: .milliseconds(1))
        var asked = 0
        await wave.load(durationMs: 15 * 60_000, from: 0) { _ in asked += 1; return nil }
        XCTAssertEqual(asked, 5)
        XCTAssertTrue(wave.unavailable)
    }

    func testClosingThePlayerStopsAskingAndIsNotAFailure() async {
        let wave = SongWave()
        var asked = 0
        let load = Task {
            await wave.load(durationMs: Self.length, from: 0) { _ in
                asked += 1
                withUnsafeCurrentTask { $0?.cancel() }
                return nil
            }
        }
        await load.value
        XCTAssertEqual(asked, 1)
        XCTAssertFalse(wave.unavailable)
    }

    func testKeepsRecentSongs() {
        let waves = SongWaves()
        let first = waves.wave(for: "0")
        for song in 1...11 { _ = waves.wave(for: "\(song)") }
        XCTAssertTrue(waves.wave(for: "0") === first)
        _ = waves.wave(for: "12")
        XCTAssertTrue(waves.wave(for: "0") === first)
        for song in 20...31 { _ = waves.wave(for: "\(song)") }
        XCTAssertFalse(waves.wave(for: "0") === first)
    }
}
