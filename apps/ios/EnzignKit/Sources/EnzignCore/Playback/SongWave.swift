import EnzignAPI
import Foundation
import Observation

/** The measured levels of one whole song. The server measures a minute at a time, so it fills in as they arrive. */
@MainActor
@Observable
public final class SongWave {
    public typealias Reader = (Int64) async -> Components.Schemas.TrackWaveform?

    public nonisolated static let bars = 60
    private static let minuteMs: Int64 = 60_000
    private static let intervalMs: Int64 = 50
    private static let perMinute = 1200
    /** For one minute, which may be damaged. */
    private static let maxTries = 3
    /** In a row, from a server that is busy or can't measure. */
    private static let maxMisses = 5

    private var minutes: [Int: [Int]] = [:]
    /** The server can't measure this song. */
    public private(set) var unavailable = false
    @ObservationIgnored private let retry: Duration

    public init(retry: Duration = .milliseconds(500)) { self.retry = retry }

    /**
     * Asks for the minute being heard first, then the rest in order. Minutes it already has are
     * not asked for again. The server measures for one device at a time, so a refused minute goes
     * to the back of the line, and one damaged minute doesn't cost the others.
     */
    public func load(durationMs: Int64, from position: Int64, read: Reader) async {
        guard !unavailable, durationMs > 0 else { return }
        let last = Int((durationMs - 1) / Self.minuteMs)
        let first = min(last, max(0, Int(position / Self.minuteMs)))
        var waiting = (Array(first...last) + Array(0..<first)).filter { minutes[$0] == nil }
        var failures: [Int: Int] = [:]
        var misses = 0
        while !waiting.isEmpty, misses < Self.maxMisses {
            if misses > 0 { try? await Task.sleep(for: retry * min(6, 1 << (misses - 1))) }
            guard !Task.isCancelled else { return }
            let minute = waiting.removeFirst()
            let answer = await read(Int64(minute) * Self.minuteMs)
            guard !Task.isCancelled else { return }
            if let samples = answer.flatMap({ Self.samples($0, minute: minute) }) {
                minutes[minute] = samples
                misses = 0
            } else {
                misses += 1
                failures[minute, default: 0] += 1
                if failures[minute] != Self.maxTries { waiting.append(minute) }
            }
        }
        unavailable = minutes.isEmpty
    }

    /** The level at a time from 0 to 1, or nil where nothing is measured. */
    public func level(at ms: Int64) -> Double? {
        guard ms >= 0, let sample = sample(ms / Self.intervalMs) else { return nil }
        let next = self.sample(ms / Self.intervalMs + 1) ?? sample
        return (Double(sample) + Double(next - sample) * Double(ms % Self.intervalMs) / Double(Self.intervalMs)) / 255
    }

    /** How far the sound at a time stands out from the two seconds on either side, from 0 to 1. */
    public func pulse(at ms: Int64) -> Double {
        guard let now = level(at: ms) else { return 0 }
        let near = stride(from: Int64(-2000), through: 2000, by: 100).compactMap { level(at: ms + $0) }
        let low = near.min() ?? now
        return min(1, max(0, (now - low) / max(0.18, (near.max() ?? now) - low)))
    }

    /**
     * Bar heights from 0 to 1, or nil where nothing is measured yet. They are relative to the
     * song's own loudest part, because most music is mastered to be loud throughout.
     */
    public func heights(durationMs: Int64, count: Int = SongWave.bars) -> [Double?] {
        let raw: [Double?] = (0..<Int64(count)).map { bar in
            let from = bar * durationMs / Int64(count) / Self.intervalMs
            let until = max(from + 1, (bar + 1) * durationMs / Int64(count) / Self.intervalMs)
            let heard = (from..<until).compactMap(sample)
            guard let peak = heard.max() else { return nil }
            return (Double(heard.reduce(0, +)) / Double(heard.count) * 0.7 + Double(peak) * 0.3) / 255
        }
        let known = raw.compactMap { $0 }
        guard let high = known.max(), let quietest = known.min() else { return raw }
        if high < 0.02 { return raw.map { $0.map { _ in 0 } } }
        let low = min(quietest, high * 0.6)
        return raw.map { $0.map { pow(($0 - low) / (high - low), 1.3) } }
    }

    private func sample(_ index: Int64) -> Int? {
        guard index >= 0, let minute = minutes[Int(index) / Self.perMinute] else { return nil }
        let offset = Int(index) % Self.perMinute
        return minute.indices.contains(offset) ? minute[offset] : nil
    }

    /** Leaves out the seconds that overlap the neighboring minutes. */
    private static func samples(_ wave: Components.Schemas.TrackWaveform, minute: Int) -> [Int]? {
        let before = Int64(minute) * minuteMs - wave.startMs
        guard Int64(wave.intervalMs) == intervalMs, wave.startMs >= 0, (0...2000).contains(before),
              wave.levels.count <= 1280, wave.levels.allSatisfy({ (0...255).contains($0) }) else { return nil }
        return Array(wave.levels.dropFirst(Int(before / intervalMs)).prefix(perMinute))
    }
}

/** The waves of the last songs, so that opening the player again doesn't measure them again. Memory only. */
@MainActor
public final class SongWaves {
    /** Long mixes would take the server too many minutes to measure. */
    public nonisolated static let longestMs: Int64 = 20 * 60_000
    private static let kept = 12
    private var songs: [(track: String, wave: SongWave)] = []

    public init() {}

    public func wave(for track: String) -> SongWave {
        let known = songs.firstIndex { $0.track == track }.map { songs.remove(at: $0).wave }
        // One that failed gets another chance the next time the player opens.
        let wave = known.flatMap { $0.unavailable ? nil : $0 } ?? SongWave()
        songs.append((track, wave))
        if songs.count > Self.kept { songs.removeFirst() }
        return wave
    }
}
