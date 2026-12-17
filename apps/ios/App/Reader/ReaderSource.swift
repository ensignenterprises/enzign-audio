import EnzignCore
import Foundation
import PDFKit

enum ReaderSource {
    static func file(_ url: URL) async throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var data = Data()
        while let bytes = try file.read(upToCount: 64 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            guard data.count + bytes.count <= maxReaderSourceBytes else { throw ReaderImportError.tooLarge }
            data.append(bytes)
        }
        return data
    }

    static func extract(_ data: Data, format: String) async throws -> Data {
        switch format.lowercased() {
        case "epub": return try epubText(data)
        case "pdf":
            guard let pdf = PDFDocument(data: data), !pdf.isEncrypted, pdf.allowsCopying else {
                throw ReaderImportError.invalidText
            }
            var text = Data()
            for index in 0..<pdf.pageCount {
                try Task.checkCancellation()
                guard let page = autoreleasepool(invoking: { pdf.page(at: index)?.string }), !page.isEmpty else { continue }
                if !text.isEmpty { text.append(contentsOf: "\n\n".utf8) }
                guard page.utf8.count + text.count <= maxReaderBookBytes else { throw ReaderImportError.tooLarge }
                text.append(contentsOf: page.utf8)
            }
            return text
        default: return data
        }
    }
}
