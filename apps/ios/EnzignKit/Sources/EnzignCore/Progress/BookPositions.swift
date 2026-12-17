import EnzignAPI
import Foundation

/// Named apart from Foundation.Progress, which apps also see.
public typealias ServerProgress = Components.Schemas.Progress

/** A spoken position: a part of a book, the offset within it and when it was recorded. */
public struct BookPosition: Codable, Equatable, Sendable {
    public let bookId: String
    public let partId: String
    public let positionMs: Int64
    public let updatedAt: Date
    public let rate: Double
    public let finished: Bool

    public init(bookId: String, partId: String, positionMs: Int64, updatedAt: Date, rate: Double = 1, finished: Bool = false) {
        self.bookId = bookId
        self.partId = partId
        self.positionMs = max(0, positionMs)
        self.updatedAt = updatedAt
        self.rate = rate
        self.finished = finished
    }

    public init(_ progress: ServerProgress) {
        self.init(
            bookId: progress.id,
            partId: progress.trackId,
            positionMs: Int64(progress.positionMs),
            updatedAt: progress.updatedAt,
            rate: Double(progress.playbackRate),
            finished: progress.finishedAt != nil
        )
    }

    /** What the progress API takes for this position. */
    public var update: Components.Schemas.ProgressUpdate {
        .init(
            trackId: partId,
            positionMs: .init(positionMs),
            playbackRate: Float(min(max(rate, 0.25), 4)),
            finished: finished,
            updatedAt: updatedAt
        )
    }
}

/** The newest recorded position, including completed books. */
public func latestPosition(local: BookPosition?, server: ServerProgress?) -> BookPosition? {
    let remote = server.map(BookPosition.init)
    return switch (local, remote) {
    case let (local?, remote?): local.updatedAt > remote.updatedAt ? local : remote
    case let (local, remote): local ?? remote
    }
}

public func newerPosition(local: BookPosition?, server: ServerProgress?) -> BookPosition? {
    let latest = latestPosition(local: local, server: server)
    return latest?.finished == true ? nil : latest
}

/** Small device-local storage, such as UserDefaults. */
public protocol KeyValueStore: AnyObject, Sendable {
    func data(forKey key: String) -> Data?
    func set(_ data: Data?, forKey key: String)
}

/**
 * Book positions saved on this device for one pairing. They are also the
 * upload queue: each flush sends every position recorded after the last one
 * the server took for that book, so positions survive restarts and offline
 * listening.
 */
public final class PositionLog: @unchecked Sendable {
    private struct Entry: Codable {
        var position: BookPosition
        var uploaded: Date?
    }

    private let store: KeyValueStore
    private let key: String
    private let lock = NSLock()

    public init(store: KeyValueStore, pairingKey: String) {
        self.store = store
        key = "positions-" + pairingKey
    }

    public func save(_ position: BookPosition) {
        lock.withLock {
            var entries = read()
            entries[position.bookId] = Entry(position: position, uploaded: entries[position.bookId]?.uploaded)
            write(entries)
        }
    }

    public func position(book: String) -> BookPosition? {
        lock.withLock { read()[book]?.position }
    }

    public func positions(books: [String]) -> [String: BookPosition] {
        lock.withLock {
            let entries = read()
            return books.reduce(into: [:]) { positions, id in positions[id] = entries[id]?.position }
        }
    }

    /** Positions the server hasn't taken yet. */
    public func pending() -> [BookPosition] {
        lock.withLock {
            read().values
                .filter { entry in entry.uploaded.map { entry.position.updatedAt > $0 } ?? true }
                .map(\.position)
                .sorted { $0.updatedAt < $1.updatedAt }
        }
    }

    public func markUploaded(_ position: BookPosition) {
        lock.withLock {
            var entries = read()
            guard var entry = entries[position.bookId] else { return }
            entry.uploaded = max(entry.uploaded ?? .distantPast, position.updatedAt)
            entries[position.bookId] = entry
            write(entries)
        }
    }

    /**
     * Sends pending positions through [send]. A position the server takes, or
     * refuses for good (4xx), is done; anything else waits for the next flush.
     */
    public func flush(_ send: (BookPosition) async throws -> Void) async {
        for position in pending() {
            guard !Task.isCancelled else { return }
            do {
                try await send(position)
                markUploaded(position)
            } catch {
                if let status = error.serverStatus, (400..<500).contains(status) { markUploaded(position) }
            }
        }
    }

    private func read() -> [String: Entry] {
        guard let data = store.data(forKey: key) else { return [:] }
        return (try? Self.decoder.decode([String: Entry].self, from: data)) ?? [:]
    }

    private func write(_ entries: [String: Entry]) {
        store.set(try? Self.encoder.encode(entries), forKey: key)
    }

    private static let encoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .millisecondsSince1970
        return encoder
    }()

    private static let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .millisecondsSince1970
        return decoder
    }()
}
