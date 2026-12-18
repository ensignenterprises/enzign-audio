/// Limits automatic recovery to one short series per outage. A brief burst of
/// playback cannot replenish the budget between repeated failures.
public struct PlaybackRetry: Sendable {
    private static let delays = [1, 3, 7]
    private var attempts = 0
    private var advancedMs: Int64 = 0

    public init() {}

    public mutating func nextDelay() -> Duration? {
        advancedMs = 0
        guard Self.delays.indices.contains(attempts) else { return nil }
        defer { attempts += 1 }
        return .seconds(Self.delays[attempts])
    }

    public mutating func advanced(by milliseconds: Int64) {
        guard attempts > 0, (1...5000).contains(milliseconds) else { return }
        advancedMs += milliseconds
        if advancedMs >= 15_000 { self = Self() }
    }
}
