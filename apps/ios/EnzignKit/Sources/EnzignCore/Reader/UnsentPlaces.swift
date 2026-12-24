import EnzignAPI
import Foundation

/**
 * Places in shared books that the server hasn't taken yet, so that closing
 * the reader without a connection loses nothing. Each keeps the revision it
 * was changed from. They are kept by title and format, because a book's ID
 * changes when its file is copied again.
 */
public final class UnsentPlaces: @unchecked Sendable {
    private let store: KeyValueStore
    private let prefix: String
    private let lock = NSLock()

    public init(store: KeyValueStore, pairingKey: String) {
        self.store = store
        prefix = "unsent-place-" + pairingKey + "/"
    }

    public subscript(book: SharedBook) -> SharedReading? { lock.withLock { read(book) } }

    public func keep(_ place: SharedReading, in book: SharedBook) {
        lock.withLock { store.set(try? JSONEncoder().encode(place), forKey: key(book)) }
    }

    /** Drops [sent], unless the reader has moved on since. */
    public func forget(_ sent: SharedReading, in book: SharedBook) {
        lock.withLock {
            if read(book)?.isSamePlace(as: sent) == true { store.set(nil, forKey: key(book)) }
        }
    }

    private func key(_ book: SharedBook) -> String { prefix + book.title + "." + book.format.rawValue }

    private func read(_ book: SharedBook) -> SharedReading? {
        store.data(forKey: key(book)).flatMap { try? JSONDecoder().decode(SharedReading.self, from: $0) }
    }
}

extension SharedReading {
    func isSamePlace(as other: SharedReading) -> Bool { with(revision: other.revision) == other }

    func with(revision: Int) -> SharedReading {
        var place = self
        place.revision = revision
        return place
    }

    fileprivate func isFurther(than other: SharedReading) -> Bool {
        (percent, chapter, item, offset) > (other.percent, other.chapter, other.item, other.offset)
    }
}

/**
 * The place to go on from. If another device saved after [kept] was read,
 * the furthest place wins, with the highlights of both.
 */
public func resolvePlace(kept: SharedReading?, server: SharedReading) -> SharedReading {
    guard let kept, !kept.isSamePlace(as: server) else { return server }
    if kept.revision == server.revision { return kept }
    var place = (kept.isFurther(than: server) ? kept : server).with(revision: server.revision)
    var seen = Set<[Int]>()
    place.marks = Array((server.marks + kept.marks).filter { seen.insert([$0.chapter, $0.item]).inserted }.prefix(100))
    return place
}

public extension Client {
    /** The profile's place in [book], after sending what this device still kept. */
    func settledPlace(in book: SharedBook, unsent: UnsentPlaces) async throws -> SharedReading {
        let server = try await getEbookReading(path: .init(ebookId: book.id)).ok.body.json
        guard let kept = unsent[book] else { return server }
        let place = resolvePlace(kept: kept, server: server)
        if place != server {
            let request = Operations.SaveEbookReading.Input(path: .init(ebookId: book.id), body: .json(place))
            guard let saved = try? await saveEbookReading(request).ok.body.json else { return place }
            unsent.forget(kept, in: book)
            return saved
        }
        unsent.forget(kept, in: book)
        return server
    }
}

/** Saves the places of one open shared book, one after another. */
public actor SharedPlaceSaver {
    private let client: Client
    private let book: SharedBook
    private let unsent: UnsentPlaces
    /** Saves without an answer. The server may have taken any one of them. */
    private var unanswered: [SharedReading] = []

    public init(client: Client, book: SharedBook, unsent: UnsentPlaces) {
        self.client = client
        self.book = book
        self.unsent = unsent
    }

    public func save(_ place: SharedReading) async throws -> SharedReading {
        unsent.keep(place, in: book)
        let saved: SharedReading
        do {
            saved = try await send(place)
        } catch {
            guard error.serverStatus == 409 else {
                unanswered = Array((unanswered + [place]).suffix(20))
                throw error
            }
            // The conflict may be with this reader's own save, whose answer was lost.
            let stored = try? await client.getEbookReading(path: .init(ebookId: book.id)).ok.body.json
            guard let stored, unanswered.contains(where: { $0.isSamePlace(as: stored) }) else { throw error }
            saved = try await send(place.with(revision: stored.revision))
        }
        unanswered = []
        unsent.forget(place, in: book)
        return saved
    }

    private func send(_ place: SharedReading) async throws -> SharedReading {
        try await client.saveEbookReading(path: .init(ebookId: book.id), body: .json(place)).ok.body.json
    }
}
