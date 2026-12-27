import EnzignAPI
import Foundation

/**
 * Places in shared books that the server hasn't taken yet, so that closing
 * the reader without a connection loses nothing. They are kept by title and
 * format, because a book's ID changes when its file is copied again.
 */
public final class UnsentPlaces: @unchecked Sendable {
    private let store: KeyValueStore
    private let prefix: String
    private let bookmarksPrefix: String
    private let lock = NSLock()

    public init(store: KeyValueStore, pairingKey: String) {
        self.store = store
        prefix = "unsent-place-" + pairingKey + "/"
        bookmarksPrefix = "bookmarks-" + pairingKey + "/"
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

    /** Bookmarks that stay on this device while the server is too old to take them. */
    public func deviceBookmarks(in book: SharedBook) -> [ReaderBookmark] {
        store.data(forKey: bookmarksKey(book)).flatMap { try? JSONDecoder().decode([ReaderBookmark].self, from: $0) } ?? []
    }

    public func keepOnDevice(_ bookmarks: [ReaderBookmark], in book: SharedBook) {
        store.set(bookmarks.isEmpty ? nil : try? JSONEncoder().encode(bookmarks), forKey: bookmarksKey(book))
    }

    private func bookmarksKey(_ book: SharedBook) -> String { "\(bookmarksPrefix)\(book.title).\(book.format.rawValue)" }

    private func key(_ book: SharedBook) -> String { "\(prefix)\(book.title).\(book.format.rawValue)" }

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
            // The open book saved while this answer was on its way.
            if stored.revision < kept.base.revision { stored = try await storedPlace(in: book) }
            // The server went back to a version without them.
            if stored.bookmarks == nil, let bookmarks = kept.place.bookmarks, !bookmarks.isEmpty {
                unsent.keepOnDevice(bookmarks, in: book)
            }
            let place = kept.resolve(stored)
            if place == stored {
                unsent.forget(kept.place, in: book)
                return stored
            }
            // Nothing sent for an earlier revision can still be taken.
            let earlier = stored.revision == kept.base.revision ? kept.sent.filter { $0 != place.fingerprint } : []
            let gone = stored.revision == kept.base.revision ? kept.gone : nil
            if unsent.replace(kept, with: KeptPlace(base: stored, place: place, sent: earlier + [place.fingerprint], gone: gone), in: book) {
                do {
                    let saved = try await storePlace(place, in: book)
                    unsent.forget(place, in: book)
                    return saved
                } catch {
                    guard error.serverStatus == 409 else { return place }
                }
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

/** Keeps and saves the places of one open shared book. */
@MainActor
public final class SharedPlaceSaver {
    private static let maxSent = 200

    private let client: Client
    private let book: SharedBook
    private let unsent: UnsentPlaces
    /** What the server last confirmed. */
    private var current: SharedReading
    private var pending: SharedReading
    /** What was kept to send since. The server may have taken any one, if its answer was lost. */
    private var sent: [String]
    private var gone: Set<ReaderBookmark>

    /** [opened] is the settled place that the reader starts from. */
    public init(client: Client, book: SharedBook, unsent: UnsentPlaces, opened: SharedReading) {
        self.client = client
        self.book = book
        self.unsent = unsent
        let kept = unsent[book]
        current = kept?.base ?? opened
        pending = (kept?.place ?? opened).with(revision: current.revision)
        sent = kept?.sent ?? []
        gone = Set(kept?.gone ?? [])
    }

    /** Keeps the place on the device at once, even while [send] waits for an answer. */
    public func keep(_ place: SharedReading) {
        let next = place.with(revision: current.revision)
        guard next != pending else { return }
        let bookmarks = Set(next.bookmarks ?? [])
        gone = gone.union(pending.bookmarks ?? []).subtracting(bookmarks)
        pending = next
        write()
    }

    /** Sends what the server hasn't confirmed, and a new book's first place. Only one call may run at a time. */
    public func send() async throws {
        while pending != current || !sent.isEmpty || current.revision == 0 {
            try await deliver()
            guard isLatest else { return }
        }
    }

    private func deliver() async throws {
        let place = pending, prints = Set(sent)
        var revision: Int
        do {
            revision = try await store(place)
        } catch {
            guard error.serverStatus == 409 else { throw error }
            let stored = try await client.storedPlace(in: book)
            guard KeptPlace(base: current, place: place, sent: sent).isOwn(stored) else { throw error }
            // The conflict was with this device's own save, whose answer was lost.
            confirm(stored)
            revision = stored.revision
            if !place.isSamePlace(as: stored) {
                revision = try await store(place.with(revision: revision))
            }
        }
        confirm(place.with(revision: revision))
        // The reader may have moved on in the meantime. Those places still have to go.
        sent.removeAll(where: prints.contains)
        if pending == current, sent.isEmpty {
            gone = []
            unsent.forget(pending, in: book)
        } else {
            writeAgain()
        }
    }

    private func store(_ place: SharedReading) async throws -> Int {
        let saved = try await client.storePlace(place, in: book)
        // The server went back to a version without bookmarks while the book was open.
        if saved.bookmarks == nil, let bookmarks = place.bookmarks { unsent.keepOnDevice(bookmarks, in: book) }
        return saved.revision
    }

    private func confirm(_ stored: SharedReading) {
        current = stored
        pending = pending.with(revision: stored.revision)
        if pending != current { writeAgain() }
    }

    /** False once the book was opened again and went on from there. */
    private var isLatest: Bool { unsent[book]?.place.isSamePlace(as: pending) ?? true }

    private func write() {
        remember()
        unsent.keep(KeptPlace(base: current, place: pending, sent: sent, gone: gone.isEmpty ? nil : Array(gone)), in: book)
    }

    /**
     * Brings this reader's own record up to date. Without one the place has
     * arrived, and a reopened book may have gone on, so none is written.
     */
    private func writeAgain() {
        if unsent[book]?.place.isSamePlace(as: pending) == true { write() } else { remember() }
    }

    private func remember() {
        if !sent.contains(pending.fingerprint) { sent.append(pending.fingerprint) }
        // The first and the latest are the likeliest to have arrived.
        if sent.count > Self.maxSent { sent.remove(at: Self.maxSent / 2) }
    }
}
