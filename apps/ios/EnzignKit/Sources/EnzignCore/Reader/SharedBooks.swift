import EnzignAPI
import Foundation

/**
 The books a server shares. The text of each stays on this device once it was needed, in the server's cache folder,
 which goes when the server is removed.
 */
public final class SharedBooks: Sendable {
    public typealias Extract = @Sendable (_ source: Data, _ format: String) async throws -> Data

    public let client: Client
    /** Nil keeps nothing. */
    private let folder: URL?
    /** Gets the text out of a file. PDFs need the app for that. */
    private let extract: Extract
    /** Whether this connection costs money and nobody allowed that. */
    let waitsForWifi: @MainActor @Sendable () -> Bool

    public init(client: Client, folder: URL?, waitsForWifi: @escaping @MainActor @Sendable () -> Bool = { false },
                extract: @escaping Extract) {
        self.client = client
        self.folder = folder
        self.waitsForWifi = waitsForWifi
        self.extract = extract
    }

    /** Whether there is a place to keep books, which searching them needs. */
    public var searchable: Bool { folder != nil }

    /** Every book, not only a page of them. What is kept of books that are gone goes too. */
    func all() async throws -> [SharedBook] {
        var books: [SharedBook] = []
        while true {
            let page = try await client.listEbooks(query: .init(offset: books.count, limit: 100)).ok.body.json
            books += page.items
            if page.nextOffset == nil || page.items.isEmpty { break }
        }
        folder?.keepOnly(books.flatMap { [file($0, "txt"), file($0, "words")] })
        return books
    }

    /** The ID comes from the server, so it is made safe for a file name. */
    private func file(_ book: SharedBook, _ kind: String) -> URL? {
        let name = book.id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        return folder?.appendingPathComponent("\(name).\(kind)")
    }

    /** Where the search of a book is kept. */
    func index(_ book: SharedBook) -> URL? { file(book, "words") }

    func has(_ book: SharedBook) -> Bool {
        file(book, "txt").map { FileManager.default.fileExists(atPath: $0.path) } ?? false
    }

    public func text(_ book: SharedBook) async throws -> Data {
        let kept = file(book, "txt")
        if let kept, let text = try? Data(contentsOf: kept) { return text }
        let text = try await extract(client.readerSource(book), book.format.rawValue)
        // Checked before it is kept, so a broken download isn't there the next time.
        _ = try readBookText(text)
        if let folder, let kept {
            // Without room for it the book still opens.
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try? text.write(to: kept, options: .atomic)
        }
        return text
    }
}

extension URL {
    func keepOnly(_ files: [URL?]) {
        let kept = Set(files.compactMap(\.?.lastPathComponent)), manager = FileManager.default
        for name in (try? manager.contentsOfDirectory(atPath: path)) ?? [] where !kept.contains(name) {
            try? manager.removeItem(at: appendingPathComponent(name))
        }
    }
}
