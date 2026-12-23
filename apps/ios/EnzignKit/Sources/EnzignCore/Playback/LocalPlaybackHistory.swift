import Foundation

public enum PlaybackKind: String, Codable, Sendable {
    case music, spoken

    public var other: Self { self == .music ? .spoken : .music }
}

public struct LocalPlaybackCursor: Codable, Equatable, Sendable {
    public var positionMs: Int64
    public var rate: Float
    public var repeating: QueueRepeat
    public var lastPlayedAt: Date?
    public var finished: Bool

    public init(positionMs: Int64, rate: Float, repeating: QueueRepeat, lastPlayedAt: Date?, finished: Bool = false) {
        self.positionMs = positionMs
        self.rate = rate
        self.repeating = repeating
        self.lastPlayedAt = lastPlayedAt
        self.finished = finished
    }

    public func resumePosition(for kind: PlaybackKind, now: Date) -> Int64 {
        guard !finished else { return 0 }
        let position = max(0, positionMs)
        if kind == .spoken, let lastPlayedAt, now.timeIntervalSince(lastPlayedAt) >= 300 {
            return max(0, position - 5000)
        }
        return position
    }

    fileprivate var valid: Bool { positionMs >= 0 && (0.25...4).contains(rate) }
}

public struct LocalPlaybackQueue: Codable, Equatable, Sendable {
    public let queue: PlaybackQueue
    public var cursor: LocalPlaybackCursor

    public init(queue: PlaybackQueue, cursor: LocalPlaybackCursor) {
        self.queue = queue
        self.cursor = cursor
    }

    public var kind: PlaybackKind { queue.isBook ? .spoken : .music }
}

public struct LocalPlaybackHistory: Codable, Equatable, Sendable {
    public private(set) var active: PlaybackKind?
    private var music: LocalPlaybackQueue?
    private var spoken: LocalPlaybackQueue?

    public init() {}

    public subscript(kind: PlaybackKind) -> LocalPlaybackQueue? {
        let entry = kind == .music ? music : spoken
        guard let entry, entry.kind == kind, entry.cursor.valid else { return nil }
        return entry
    }

    public var current: LocalPlaybackQueue? { active.flatMap { self[$0] } }

    /** Takes a track that became a story out of the saved music. */
    public mutating func removeMusic(_ track: String) {
        guard let saved = music, let queue = saved.queue.without(track) else {
            music = nil
            return
        }
        var cursor = saved.cursor
        if queue.item.id != saved.queue.item.id {
            cursor.positionMs = 0
            cursor.finished = false
        }
        music = LocalPlaybackQueue(queue: queue, cursor: cursor)
    }

    public mutating func remember(_ entry: LocalPlaybackQueue) {
        active = entry.kind
        switch entry.kind {
        case .music: music = entry
        case .spoken: spoken = entry
        }
    }
}

/// One store per pairing. A checkpoint only applies to the queue revision it was written for.
/// Position writes stay small even for a library-wide shuffle.
public struct LocalPlaybackStore: Sendable {
    private struct Snapshot: Codable {
        let revision: UUID
        let history: LocalPlaybackHistory
    }

    private struct Checkpoint: Codable {
        let revision: UUID
        let cursor: LocalPlaybackCursor
    }

    private let snapshotURL: URL
    private let checkpointURL: URL
    private var revision: UUID?

    public init(directory: URL, pairingID: UUID) {
        snapshotURL = directory.appendingPathComponent(pairingID.uuidString + ".json")
        checkpointURL = directory.appendingPathComponent(pairingID.uuidString + "-position.json")
    }

    public mutating func load() -> LocalPlaybackHistory {
        guard let snapshot = read(Snapshot.self, from: snapshotURL) else {
            revision = nil
            return LocalPlaybackHistory()
        }
        revision = snapshot.revision
        var history = snapshot.history
        if let checkpoint = read(Checkpoint.self, from: checkpointURL), checkpoint.revision == snapshot.revision,
           checkpoint.cursor.valid, var entry = history.current {
            entry.cursor = checkpoint.cursor
            history.remember(entry)
        }
        return history
    }

    public mutating func save(_ history: LocalPlaybackHistory) throws {
        let revision = UUID()
        try write(Snapshot(revision: revision, history: history), to: snapshotURL)
        self.revision = revision
    }

    public func checkpoint(_ cursor: LocalPlaybackCursor) throws {
        guard let revision else { return }
        try write(Checkpoint(revision: revision, cursor: cursor), to: checkpointURL)
    }

    private func read<T: Decodable>(_ type: T.Type, from url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }

    private func write<T: Encodable>(_ value: T, to url: URL) throws {
        let data = try JSONEncoder().encode(value)
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: .atomic)
        #endif
    }
}
