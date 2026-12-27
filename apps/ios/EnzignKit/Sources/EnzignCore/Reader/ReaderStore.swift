import Foundation

/**
 * The local bookshelf: imported plain-text books kept on this device only,
 * never sent to the server. Each book's text is a file; an index holds
 * titles, reading positions and settings.
 */
public final class ReaderStore: @unchecked Sendable {
    private struct Index: Codable {
        var books: [ReaderBook] = []
        var settings = ReaderSettings()
    }

    private let directory: URL
    private let lock = NSLock()
    private let now: () -> Date

    public init(directory: URL, now: @escaping () -> Date = Date.init) {
        self.directory = directory
        self.now = now
    }

    /** Books, most recently opened first. */
    public func books() throws -> [ReaderBook] {
        try lock.withLock {
            try read().books.sorted { $0.lastOpened > $1.lastOpened }
        }
    }

    @discardableResult
    public func importBook(named name: String, data: Data) throws -> ReaderBook {
        let text = try readBookText(data)
        return try lock.withLock {
            var index = try read()
            guard index.books.count < maxReaderBooks else { throw ReaderImportError.libraryFull }
            let book = ReaderBook(id: UUID(), title: readerTitle(name), position: ReaderPosition(), lastOpened: .distantPast, sizeBytes: Int64(text.utf8.count))
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try Data(text.utf8).write(to: textFile(book.id), options: .atomic)
            index.books.append(book)
            try write(index)
            return book
        }
    }

    /** Opens a book: its chapters and saved reading position. */
    public func document(_ id: UUID) throws -> ReaderDocument? {
        try lock.withLock {
            let index = try read()
            guard let at = index.books.firstIndex(where: { $0.id == id }) else { return nil }
            let text = try String(contentsOf: textFile(id), encoding: .utf8)
            return ReaderDocument(book: index.books[at], chapters: readerChapters(text))
        }
    }

    public func savePosition(_ position: ReaderPosition, book id: UUID, marks: [ReaderMark]? = nil,
                             bookmarks: [ReaderBookmark]? = nil) throws {
        try lock.withLock {
            var index = try read()
            guard let at = index.books.firstIndex(where: { $0.id == id }) else { return }
            index.books[at].position = position
            index.books[at].lastOpened = now()
            if let marks { index.books[at].marks = marks }
            if let bookmarks { index.books[at].bookmarks = bookmarks }
            try write(index)
        }
    }

    public func remove(_ id: UUID) throws {
        try lock.withLock {
            var index = try read()
            index.books.removeAll { $0.id == id }
            try write(index)
            try? FileManager.default.removeItem(at: textFile(id))
        }
    }

    public func settings() throws -> ReaderSettings {
        try lock.withLock { try read().settings }
    }

    public func saveSettings(_ settings: ReaderSettings) throws {
        try lock.withLock {
            var index = try read()
            index.settings = settings
            try write(index)
        }
    }

    private var indexFile: URL { directory.appendingPathComponent("index.json") }

    private func textFile(_ id: UUID) -> URL {
        directory.appendingPathComponent(id.uuidString.lowercased() + ".txt")
    }

    private func read() throws -> Index {
        guard FileManager.default.fileExists(atPath: indexFile.path) else { return Index() }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .millisecondsSince1970
        return try decoder.decode(Index.self, from: Data(contentsOf: indexFile))
    }

    private func write(_ index: Index) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .millisecondsSince1970
        try encoder.encode(index).write(to: indexFile, options: .atomic)
    }
}
