import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif
import ZIPFoundation

public let maxReaderSourceBytes = 32 * 1024 * 1024

/** Extract only the spine's text. No WebView, filesystem extraction or external resource loading. */
public func epubText(_ data: Data) throws -> Data {
    guard data.count <= maxReaderSourceBytes else { throw ReaderImportError.tooLarge }
    let archive = try Archive(data: data, accessMode: .read)
    var entries: [String: Entry] = [:]
    for entry in archive {
        guard entries.count < 10_000, entries[entry.path] == nil else { throw ReaderImportError.invalidText }
        entries[entry.path] = entry
    }

    var remaining = 8 * maxReaderBookBytes
    func read(_ path: String) throws -> BookXML {
        guard let entry = entries[path], entry.type == .file else { throw ReaderImportError.invalidText }
        guard entry.uncompressedSize <= remaining else { throw ReaderImportError.tooLarge }
        var document = Data()
        let checksum = try archive.extract(entry) { chunk in
            guard chunk.count <= remaining else { throw ReaderImportError.tooLarge }
            remaining -= chunk.count
            document.append(chunk)
        }
        guard checksum == entry.checksum, document.count == entry.uncompressedSize else {
            throw ReaderImportError.invalidText
        }
        return try BookXML.parse(document)
    }

    guard let package = try read("META-INF/container.xml").package else { throw ReaderImportError.invalidText }
    let manifest = try read(package)
    guard !manifest.order.isEmpty, manifest.order.count <= 2000 else { throw ReaderImportError.invalidText }
    var plain = Data()
    var seen = Set<String>()
    for id in manifest.order {
        guard let href = manifest.files[id], let path = chapterPath(package: package, href: href) else {
            throw ReaderImportError.invalidText
        }
        guard seen.insert(path).inserted else { continue }
        let text = try read(path).body.split(separator: "\n").map { line in
            line.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        }.filter { !$0.isEmpty }.joined(separator: "\n")
        if text.isEmpty { continue }
        if !plain.isEmpty { plain.append(contentsOf: "\n\n".utf8) }
        guard plain.count + text.utf8.count <= maxReaderBookBytes else { throw ReaderImportError.tooLarge }
        plain.append(contentsOf: text.utf8)
    }
    guard !plain.isEmpty else { throw ReaderImportError.invalidText }
    return plain
}

private func chapterPath(package: String, href: String) -> String? {
    guard let path = href.components(separatedBy: "#").first?.removingPercentEncoding,
          !path.hasPrefix("/"), !path.contains(":") else { return nil }
    var parts = Array(package.split(separator: "/").dropLast())
    for part in path.split(separator: "/") where part != "." {
        if part == ".." {
            guard parts.popLast() != nil else { return nil }
        } else { parts.append(part) }
    }
    return parts.joined(separator: "/")
}

private final class BookXML: NSObject, XMLParserDelegate {
    var package: String?
    var files: [String: String] = [:]
    var order: [String] = []
    var body = ""
    private var inBody = false
    private var hiddenDepth = 0
    private let ignored: Set<String> = ["script", "style", "iframe", "object", "svg", "nav"]
    private let paragraphs: Set<String> = ["p", "div", "li", "br", "h1", "h2", "h3", "h4", "h5", "h6", "section", "tr"]

    static func parse(_ data: Data) throws -> BookXML {
        // Reject custom entity definitions before parsing, including alternate encodings.
        guard let xml = String(data: data, encoding: .utf8), !xml.utf8.contains(0),
              !xml.contains("<!ENTITY") else { throw ReaderImportError.invalidText }
        let parser = XMLParser(data: data)
        let reader = BookXML()
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.externalEntityResolvingPolicy = .never
        parser.delegate = reader
        guard parser.parse(), parser.parserError == nil else { throw ReaderImportError.invalidText }
        return reader
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String]) {
        if ignored.contains(name) { hiddenDepth += 1 }
        guard hiddenDepth == 0 else { return }
        switch name {
        case "rootfile" where package == nil: package = attributes["full-path"]
        case "item":
            if let id = attributes["id"] { files[id] = attributes["href"] }
        case "itemref":
            if let id = attributes["idref"] { order.append(id) }
        case "body": inBody = true
        default:
            if inBody && paragraphs.contains(name) { body += "\n" }
        }
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if ignored.contains(name) { hiddenDepth -= 1 }
        guard hiddenDepth == 0 else { return }
        if name == "body" { inBody = false }
        if inBody && paragraphs.contains(name) { body += "\n" }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if inBody && hiddenDepth == 0 { body += string.replacingOccurrences(of: "\n", with: " ") }
    }
}
