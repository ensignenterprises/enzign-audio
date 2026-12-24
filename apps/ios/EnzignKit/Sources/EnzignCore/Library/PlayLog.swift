import EnzignAPI
import Foundation

/** Something this device played. [sentAt] is nil until the server took it. */
public struct Play: Codable, Equatable, Sendable {
    public let entry: ShelfEntry
    public let at: Date
    public var sentAt: Date?
}

/**
 * What this device played for one pairing, newest first. The player records
 * here, wherever playback was started, and the recents page shows it at once.
 * It is also the upload queue, so a play without a connection reaches the
 * server later.
 */
public final class PlayLog: @unchecked Sendable {
    /** As many as the server keeps for a profile. */
    private static let limit = 200
    private static let fresh: TimeInterval = 60

    private let store: KeyValueStore
    private let key: String
    private let now: @Sendable () -> Date
    private let lock = NSLock()

    public init(store: KeyValueStore, pairingKey: String, now: @escaping @Sendable () -> Date = { Date() }) {
        self.store = store
        self.now = now
        key = "plays-" + pairingKey
    }

    public var plays: [Play] { lock.withLock { read() } }

    public func record(_ entry: ShelfEntry) {
        let play = Play(entry: entry, at: now())
        change { plays in Array(([play] + plays.filter { $0.entry.id != entry.id }).prefix(Self.limit)) }
    }

    /** Sends the oldest first, and stops at the first that has to wait. */
    public func flush(_ client: Client) async {
        for play in plays.filter({ $0.sentAt == nil }).reversed() {
            guard !Task.isCancelled, await send(play, client) else { return }
            var sent = play
            sent.sentAt = now()
            change { plays in plays.map { $0 == play ? sent : $0 } }
        }
    }

    /** Returns true when the server took the play or will never take it. */
    private func send(_ play: Play, _ client: Client) async -> Bool {
        // The server's clock is the better one, unless the play had to wait.
        let waited = !(0...Self.fresh).contains(now().timeIntervalSince(play.at))
        do {
            _ = try await client.markPlayed(
                path: .init(kind: play.entry.kind, itemId: play.entry.itemId),
                body: .json(.init(playedAt: waited ? play.at : nil))
            ).noContent
            return true
        } catch {
            guard let status = error.serverStatus else { return false }
            return (400..<500).contains(status) && status != 401 && status != 403
        }
    }

    private func change(_ edit: ([Play]) -> [Play]) {
        lock.withLock { store.set(try? JSONEncoder().encode(edit(read())), forKey: key) }
    }

    private func read() -> [Play] {
        store.data(forKey: key).flatMap { try? JSONDecoder().decode([Play].self, from: $0) } ?? []
    }
}

/**
 * The server's list, asked for at [listedAt], with this device's plays that it
 * can't have yet on top. [plays] are newest first, as the log keeps them.
 */
public func recentEntries(listed: [ShelfEntry], listedAt: Date, plays: [Play], limit: Int = 40) -> [ShelfEntry] {
    var seen = Set<String>()
    let newer = plays.filter { play in play.sentAt.map { $0 >= listedAt } ?? true }
    return Array((newer.map(\.entry) + listed).filter { seen.insert($0.id).inserted }.prefix(limit))
}

extension PlaybackQueue {
    /**
     * What recents show for the item playing: its story, the album if the
     * queue is that one album, or else the song.
     */
    public var playedEntry: ShelfEntry {
        let collection = item.collection ?? item.title
        if let book = item.bookId { return ShelfEntry(id: book, title: collection, artist: item.artist, isBook: true) }
        if let album = item.albumId, items.count > 1, items.allSatisfy({ $0.albumId == album }) {
            return ShelfEntry(id: album, title: collection, artist: item.artist, isBook: false)
        }
        return ShelfEntry(song: item.id, title: item.title, artist: item.artist, albumId: item.albumId, album: collection)
    }
}
