import Foundation

/** A book on this device, or one that a server shares. */
public struct ShelfBook: Identifiable, Equatable, Sendable {
    public enum Place: Equatable, Sendable {
        case local(UUID)
        case shared(SharedBook)
    }

    public let title: String
    public let sizeBytes: Int64
    public let place: Place

    public var id: String {
        switch place {
        case let .local(id): id.uuidString
        case let .shared(book): book.id
        }
    }

    public var isShared: Bool { if case .shared = place { true } else { false } }
}

/** A find with what a list shows of it. */
public struct ReaderPassage: Hashable, Sendable {
    public let find: ReaderFind
    public let snippet: ReaderSnippet
    public let chapter: String
    public let percent: Int
}

public extension ReaderDocument {
    func passage(_ find: ReaderFind) -> ReaderPassage {
        let at = words.position(ofWord: find.word)
        return ReaderPassage(find: find, snippet: words.snippet(find), chapter: chapters[at.chapter].title, percent: at.percent)
    }
}

/**
 The books on this device and a server's shared ones, each with its words in a file, so that a search reads a few
 megabytes instead of every book again.
 */
public struct SearchableBooks: Sendable {
    private static let passages = 3
    private let store: ReaderStore
    private let folder: URL
    private let server: SharedBooks?

    public init(store: ReaderStore, folder: URL, server: SharedBooks?) {
        self.store = store
        self.folder = folder
        self.server = server
    }

    func onDevice() async throws -> [ShelfBook] {
        let books = try store.books().map { ShelfBook(title: $0.title, sizeBytes: $0.sizeBytes ?? 0, place: .local($0.id)) }
        folder.keepOnly(books.map(index))
        return books
    }

    func shared() async throws -> [ShelfBook] {
        try await server?.all().map { ShelfBook(title: $0.title, sizeBytes: $0.sizeBytes, place: .shared($0)) } ?? []
    }

    private func index(_ book: ShelfBook) -> URL? {
        switch book.place {
        case let .local(id): folder.appendingPathComponent("\(id.uuidString).words")
        case let .shared(book): server?.index(book)
        }
    }

    /** Nil when the book hasn't been read yet, and 0 when there is no text in it. */
    func wordCount(_ book: ShelfBook) -> Int? { index(book).flatMap(ReaderSearch.wordCount) }

    @MainActor
    func waitsForWifi(_ book: ShelfBook) -> Bool {
        guard case let .shared(book) = book.place, let server else { return false }
        return !server.has(book) && server.waitsForWifi()
    }

    /** Reads a book for the first time, and returns how many words it has. */
    func read(_ book: ShelfBook) async throws -> Int {
        var found: ReaderDocument?
        // A scan has no text. It is remembered as a book without words, so it isn't downloaded each time.
        do { found = try await document(book) } catch is ReaderImportError {}
        let empty = ReaderBook(id: UUID(), title: book.title, position: ReaderPosition(), lastOpened: .distantPast)
        let document = found ?? ReaderDocument(book: empty, chapters: [])
        guard let index = index(book) else { return 0 }
        try ReaderSearch(document).write(to: index)
        return document.words.total
    }

    func find(_ query: String, in book: ShelfBook) async -> BookFind {
        let finds = index(book).flatMap(ReaderSearch.init(file:))?.find(query)
        return BookFind(book: book, titled: titleHas(book.title, query), finds: finds ?? ReaderFinds(query: query, finds: []))
    }

    /** The first few passages of a book, with their text. */
    func passages(_ find: BookFind) async throws -> [ReaderPassage] {
        guard let document = try await document(find.book) else { return [] }
        return find.hits.prefix(Self.passages).map(document.passage)
    }

    private func document(_ book: ShelfBook) async throws -> ReaderDocument? {
        switch book.place {
        case let .local(id): return try store.document(id)
        case let .shared(shared):
            guard let text = try await server?.text(shared) else { return nil }
            return ReaderDocument(book: ReaderBook(id: UUID(), title: book.title, position: ReaderPosition(), lastOpened: .distantPast),
                                  chapters: readerChapters(try readBookText(text)))
        }
    }
}

/** Whether a title has these words, where the last one may be half typed. */
func titleHas(_ title: String, _ query: String) -> Bool {
    let split = { (text: String) in readerWords(text).map { searchWord((text as NSString).substring(with: $0)) } }
    let words = split(title), terms = split(query)
    guard let last = terms.last, words.count >= terms.count else { return false }
    return (0...words.count - terms.count).contains { start in
        words[start + terms.count - 1].hasPrefix(last) && words[start...].starts(with: terms.dropLast())
    }
}
