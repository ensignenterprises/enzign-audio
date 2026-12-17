import EnzignAPI
import Foundation
import OpenAPIRuntime

public typealias SharedBook = Components.Schemas.Ebook
public typealias SharedReading = Components.Schemas.EbookReading

public extension Client {
    func readerSource(_ book: SharedBook) async throws -> Data {
        guard book.sizeBytes > 0, book.sizeBytes <= maxReaderSourceBytes else { throw ReaderImportError.tooLarge }
        let body = try await getEbookContent(path: .init(ebookId: book.id)).ok.body.binary
        let data = try await Data(collecting: body, upTo: Int(book.sizeBytes))
        guard data.count == book.sizeBytes else { throw ReaderImportError.invalidText }
        return data
    }

    func shareBook(filename: String, data: Data) async throws {
        guard data.count <= maxReaderSourceBytes else { throw ReaderImportError.tooLarge }
        _ = try await uploadEbook(query: .init(filename: filename), body: .binary(HTTPBody(data))).created
    }
}
