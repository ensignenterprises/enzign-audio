import Foundation
import Observation

/** What a search found in one book. */
public struct BookFind: Identifiable, Equatable, Sendable {
    let listed: ListedBook
    /** The title has what was typed. */
    public let titled: Bool
    let finds: ReaderFinds

    public var book: ShelfBook { listed.book }
    public var id: String { book.id }
    /** A word that is only part of another isn't as good as the word itself in another book. */
    var exact: Bool { titled || finds.exact && finds.likeness == 1 && !finds.finds.isEmpty }
    /** Passages that are only alike say nothing about a book that was found by its title. */
    public var hits: [ReaderFind] { titled && !finds.exact ? [] : finds.finds }
}

/** What a search found in every book it has been through. */
public struct LibraryFinds: Equatable, Sendable {
    public let query: String
    let searched: [BookFind]
    /** Without exact matches `shown` has the books with passages that come close, the closest first. */
    public let exact: Bool
    public let shown: [BookFind]

    init(query: String, searched: [BookFind]) {
        self.query = query
        self.searched = searched
        exact = searched.contains(where: \.exact)
        if exact {
            shown = searched.filter { $0.exact && $0.titled } + searched.filter { $0.exact && !$0.titled }
        } else {
            shown = searched.filter { !$0.hits.isEmpty }.enumerated().sorted {
                ($1.element.finds.likeness, $0.offset) < ($0.element.finds.likeness, $1.offset)
            }.map(\.element)
        }
    }
}

/** The search of all books. */
@MainActor
@Observable
public final class LibrarySearching {
    /** Starts the search again when it changes. */
    public struct Work: Equatable {
        let query: String
        let books: [String]
    }

    @ObservationIgnored private let books: SearchableBooks
    public var query = "" { didSet { if query != oldValue { typed = .now } } }
    @ObservationIgnored private var typed = ContinuousClock.now
    public private(set) var finds: LibraryFinds?
    /** The first few finds of each book with their text, once the list got to them. */
    public private(set) var passages: [String: [ReaderPassage]] = [:]
    @ObservationIgnored private var loading: Task<Void, Never>?

    /** Every book, in the order of the shelves. */
    private var listed: [ListedBook] = []
    private var searching = false
    private var listing = false
    /** Books being read for the first time: how many are done, and of how many. */
    public private(set) var progress: (done: Int, of: Int)?
    /** Books without any text, such as scans. */
    public private(set) var unreadable = 0
    /** Shared books that would use mobile data. */
    public private(set) var waiting: [ShelfBook] = []
    /** Whether shared books are missing because the server didn't answer. */
    public private(set) var unreachable = false
    /** Raised to read the books again, after mobile data was allowed or the server was away. */
    public private(set) var round = 0
    @ObservationIgnored private var mobileData = false

    public init(books: SearchableBooks) { self.books = books }

    public var busy: Bool { searching || listing || progress != nil }
    public var isBlank: Bool { query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    /** Whether `finds` belong to what is typed now. Older ones stay in sight, but don't open. */
    public var current: Bool { finds?.query == query }
    public var work: Work { Work(query: query, books: listed.map(\.id)) }

    public func tryAgain() { round += 1 }

    public func useMobileData() {
        mobileData = true
        round += 1
    }

    /** Lists all books and reads those that are new. */
    public func prepare() async {
        listing = true
        waiting = []
        unreachable = false
        defer {
            listing = false
            progress = nil
        }
        let books = books
        var all = (try? await apart { try await books.onDevice() }) ?? []
        await sort(all)
        do { all += try await apart { try await books.shared() } } catch { unreachable = !Task.isCancelled }
        let missing = await sort(all)
        listing = false
        guard !Task.isCancelled else { return }
        await read(missing)
    }

    /** Offers the books to the search, and returns those that have to be read first. */
    @discardableResult
    private func sort(_ all: [ShelfBook]) async -> [ShelfBook] {
        let books = books
        let counts = await Task.detached { all.map(books.wordCount) }.value
        listed = zip(all, counts).map { ListedBook(book: $0, read: $1 != nil) }
        unreadable = counts.filter { $0 == 0 }.count
        return zip(all, counts).filter { $0.1 == nil }.map(\.0)
    }

    private func read(_ missing: [ShelfBook]) async {
        let books = books
        for (index, book) in missing.enumerated() {
            // Asked for each one, because the phone can leave the Wi-Fi at any time.
            if !mobileData, books.waitsForWifi(book) {
                waiting.append(book)
                continue
            }
            progress = (index, missing.count)
            do {
                let words = try await apart { try await books.read(book) }
                if words == 0 { unreadable += 1 }
                if let at = listed.firstIndex(where: { $0.book.id == book.id }) { listed[at].read = true }
            } catch {
                if Task.isCancelled { return }
                // The next one would only wait for the server as long as this one did.
                if book.isShared, error.serverStatus == nil {
                    unreachable = true
                    return
                }
            }
        }
    }

    /** Off the main thread, and stopped along with the caller. */
    private func apart<T: Sendable>(_ action: @escaping @Sendable () async throws -> T) async throws -> T {
        let task = Task.detached(priority: .userInitiated, operation: action)
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }

    /** Goes through the books that are ready and weren't searched for this yet. */
    public func search() async {
        let wanted = query
        guard !isBlank else {
            finds = nil
            passages = [:]
            return
        }
        if finds?.query != wanted {
            do { try await Task.sleep(until: typed + .milliseconds(300), clock: .continuous) } catch { return }
        }
        searching = true
        defer { searching = false }
        let books = books, order = listed
        var found: [String: BookFind] = [:]
        if let finds, finds.query == wanted { for find in finds.searched { found[find.listed.id] = find } }
        for book in order where found[book.id] == nil {
            guard let find = try? await apart({ await books.find(wanted, in: book) }), !Task.isCancelled else { return }
            found[book.id] = find
            // The finds of the query before stay in sight until there is something else to show.
            if find.exact || finds?.query == wanted { show(wanted, order.compactMap { found[$0.id] }) }
        }
        show(wanted, order.compactMap { found[$0.id] })
    }

    private func show(_ query: String, _ searched: [BookFind]) {
        if finds?.query != query { passages = [:] }
        finds = LibraryFinds(query: query, searched: searched)
    }

    /** One book at a time, because a long one takes a lot of memory. */
    public func load(_ find: BookFind) async {
        guard let query = finds?.query, passages[find.id] == nil else { return }
        let books = books, before = loading
        let task = Task {
            await before?.value
            guard finds?.query == query, passages[find.id] == nil else { return }
            let loaded = (try? await apart { try await books.passages(find) }) ?? []
            if finds?.query == query { passages[find.id] = loaded }
        }
        loading = task
        await task.value
    }
}
