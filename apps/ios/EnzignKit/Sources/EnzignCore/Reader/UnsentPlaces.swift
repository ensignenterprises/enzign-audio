import EnzignAPI
import Foundation

/**
 * Places in shared books that the server hasn't taken yet, so that closing
 * the reader without a connection loses nothing. They are kept by title,
 * format and size, because a book's ID changes when its file is copied again.
 */
public final class UnsentPlaces: @unchecked Sendable {
    private let store: KeyValueStore
    private let prefix: String
    private let lock = NSLock()

    public init(store: KeyValueStore, pairingKey: String) {
        self.store = store
        prefix = "unsent-place-" + pairingKey + "/"
    }

    public subscript(book: SharedBook) -> KeptPlace? { lock.withLock { read(book) } }

    func keep(_ kept: KeptPlace, in book: SharedBook) {
        lock.withLock { write(kept, book) }
    }

    /** Returns false, and changes nothing, if the reader has moved on from [expected]. */
    func replace(_ expected: KeptPlace, with kept: KeptPlace, in book: SharedBook) -> Bool {
        lock.withLock {
            guard read(book) == expected else { return false }
            write(kept, book)
            return true
        }
    }

    /** Drops [sent], unless the reader has moved on since. */
    func forget(_ sent: SharedReading, in book: SharedBook) {
        lock.withLock {
            if read(book)?.place.isSamePlace(as: sent) == true { store.set(nil, forKey: key(book)) }
        }
    }

    private func key(_ book: SharedBook) -> String { "\(prefix)\(book.title).\(book.format.rawValue)/\(book.sizeBytes)" }

    private func read(_ book: SharedBook) -> KeptPlace? {
        store.data(forKey: key(book)).flatMap { try? JSONDecoder().decode(KeptPlace.self, from: $0) }
    }

    private func write(_ kept: KeptPlace, _ book: SharedBook) {
        store.set(try? JSONEncoder().encode(kept), forKey: key(book))
    }
}

public extension Client {
    /** The profile's place in [book], after sending what this device still kept. */
    func settledPlace(in book: SharedBook, unsent: UnsentPlaces) async throws -> SharedReading {
        var stored = try await storedPlace(in: book)
        for _ in 0..<3 {
            guard let kept = unsent[book] else { return stored }
            let place = kept.resolve(stored)
            if place == stored {
                unsent.forget(kept.place, in: book)
                return stored
            }
            // Nothing sent for an earlier revision can still be taken.
            let earlier = stored.revision == kept.base.revision ? kept.sent.filter { $0 != place.fingerprint } : []
            let trying = KeptPlace(base: stored, place: place, sent: earlier + [place.fingerprint])
            guard unsent.replace(kept, with: trying, in: book) else { continue }
            do {
                let saved = try await storePlace(place, in: book)
                unsent.forget(place, in: book)
                return saved
            } catch {
                guard error.serverStatus == 409 else { return place }
            }
            // The open book or another device saved in between.
            stored = try await storedPlace(in: book)
        }
        return unsent[book]?.place ?? stored
    }

    internal func storedPlace(in book: SharedBook) async throws -> SharedReading {
        try await getEbookReading(path: .init(ebookId: book.id)).ok.body.json
    }

    internal func storePlace(_ place: SharedReading, in book: SharedBook) async throws -> SharedReading {
        try await saveEbookReading(path: .init(ebookId: book.id), body: .json(place)).ok.body.json
    }
}

/** Saves the places of one open shared book. Only one [save] may run at a time. */
@MainActor
public final class SharedPlaceSaver {
    private static let maxSent = 200

    private let client: Client
    private let book: SharedBook
    private let unsent: UnsentPlaces
    /** What the server last confirmed. */
    private var current: SharedReading
    /** What was sent since. The server may have taken any one, if its answer was lost. */
    private var sent: [String]

    /** [opened] is the settled place that the reader starts from. */
    public init(client: Client, book: SharedBook, unsent: UnsentPlaces, opened: SharedReading) {
        self.client = client
        self.book = book
        self.unsent = unsent
        let kept = unsent[book]
        current = kept?.base ?? opened
        sent = kept?.sent ?? []
    }

    /** Before sending, so that closing the app in between loses nothing. */
    public func keep(_ place: SharedReading) {
        let place = place.with(revision: current.revision)
        if !sent.contains(place.fingerprint) { sent.append(place.fingerprint) }
        // The first and the latest are the likeliest to have arrived.
        if sent.count > Self.maxSent { sent.remove(at: Self.maxSent / 2) }
        unsent.keep(KeptPlace(base: current, place: place, sent: sent), in: book)
    }

    public func save(_ place: SharedReading) async throws {
        keep(place)
        do {
            current = try await client.storePlace(place.with(revision: current.revision), in: book)
        } catch {
            guard error.serverStatus == 409 else { throw error }
            let stored = try await client.storedPlace(in: book)
            guard KeptPlace(base: current, place: place, sent: sent).isOwn(stored) else { throw error }
            // The conflict was with this device's own save, whose answer was lost.
            current = stored
            if !place.isSamePlace(as: stored) {
                keep(place)
                current = try await client.storePlace(place.with(revision: stored.revision), in: book)
            }
        }
        sent = []
        unsent.forget(place, in: book)
    }
}
