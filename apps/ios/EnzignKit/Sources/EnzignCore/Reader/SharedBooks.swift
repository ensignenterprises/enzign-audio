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
    let folder: BookFolder?
    /** Gets the text out of a file. PDFs need the app for that. */
    private let extract: Extract
    /** Whether this connection costs money and nobody allowed that. */
    let waitsForWifi: @MainActor @Sendable () -> Bool

    public init(client: Client, folder: BookFolder?, waitsForWifi: @escaping @MainActor @Sendable () -> Bool = { false },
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
        folder?.keepOnly(Set(books.flatMap { [name($0, "txt"), index($0)] }))
        return books
    }

    /** The ID comes from the server, so it is made safe for a file name. */
    private func name(_ book: SharedBook, _ kind: String) -> String {
        "\(book.id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "").\(kind)"
    }

    /** Where the search of a book is kept. */
    func index(_ book: SharedBook) -> String { name(book, "words") }

    func has(_ book: SharedBook) -> Bool {
        folder.map { FileManager.default.fileExists(atPath: $0.file(name(book, "txt")).path) } ?? false
    }

    public func text(_ book: SharedBook) async throws -> Data {
        let name = name(book, "txt")
        if let folder, let text = try? Data(contentsOf: folder.file(name)) { return text }
        let source = try await client.readerSource(book), text: Data
        do {
            text = try await extract(source, book.format.rawValue)
        } catch let error where error is ReaderImportError || error is CancellationError {
            throw error
        } catch {
            // All of it was downloaded, so the file is damaged.
            throw ReaderImportError.invalidText
        }
        // Checked before it is kept, so a broken download isn't there the next time.
        _ = try readBookText(text)
        // Without room for it the book still opens.
        try? folder?.write(text, to: name)
        return text
    }
}
