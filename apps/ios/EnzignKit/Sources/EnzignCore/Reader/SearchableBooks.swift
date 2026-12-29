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

struct ListedBook: Identifiable, Equatable, Sendable {
    let book: ShelfBook
    /** Whether its text can be searched, and not only its title. */
    var read: Bool

    /** Different once it was read, so it is searched again. */
    var id: String { read ? book.id : book.id + " unread" }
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
    private let folder: BookFolder
    private let server: SharedBooks?

    public init(store: ReaderStore, folder: URL, server: SharedBooks?) {
        self.store = store
        self.folder = BookFolder(url: folder)
        self.server = server
    }

    func onDevice() async throws -> [ShelfBook] {
        let books = try store.books().map { ShelfBook(title: $0.title, sizeBytes: $0.sizeBytes ?? 0, place: .local($0.id)) }
        folder.keepOnly(Set(books.compactMap { index($0)?.name }))
        return books
    }

    func shared() async throws -> [ShelfBook] {
        try await server?.all().map { ShelfBook(title: $0.title, sizeBytes: $0.sizeBytes, place: .shared($0)) } ?? []
    }

    private func index(_ book: ShelfBook) -> (folder: BookFolder, name: String)? {
        switch book.place {
        case let .local(id): (folder, "\(id.uuidString).words")
        case let .shared(book): server.flatMap { server in server.folder.map { ($0, server.index(book)) } }
        }
    }

    private func file(_ book: ShelfBook) -> URL? { index(book).map { $0.folder.file($0.name) } }

    /** Nil when the book has to be read first, and 0 when there is no text in it. */
    func wordCount(_ book: ShelfBook) -> Int? {
        guard let count = file(book).flatMap(ReaderSearch.wordCount) else { return nil }
        // The system may have deleted the text alone, and showing a passage needs it.
        if count > 0, case let .shared(book) = book.place, server?.has(book) == false { return nil }
        return count
    }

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
        if let index = index(book) { try index.folder.write(ReaderSearch(document).data(), to: index.name) }
        return document.words.total
    }

    /** Finds only the title of a book that wasn't read. */
    func find(_ query: String, in listed: ListedBook) async -> BookFind {
        let finds = listed.read ? file(listed.book).flatMap(ReaderSearch.init(file:))?.find(query) : nil
        return BookFind(listed: listed, titled: titleHas(listed.book.title, query),
                        finds: finds ?? ReaderFinds(query: query, finds: []))
    }

    /** The first few passages of a book, with their text. */
    func passages(_ find: BookFind) async throws -> [ReaderPassage] {
        guard !find.hits.isEmpty, await !waitsForWifi(find.book), let document = try await document(find.book) else { return [] }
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
