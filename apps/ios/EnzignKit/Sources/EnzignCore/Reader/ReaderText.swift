import EnzignAPI
import Foundation

public typealias ReaderMark = Components.Schemas.EbookMark

public let maxReaderBookBytes = 1024 * 1024
public let maxReaderBooks = 100
private let maxTitleLength = 120
private let maxBlockLength = 960

public struct ReaderChapter: Equatable, Sendable {
    public let title: String
    /** Paragraph-sized blocks of text; an empty block is a blank line. */
    public let blocks: [String]
}

public struct ReaderPosition: Codable, Equatable, Sendable {
    public var chapter: Int
    public var block: Int
    public var percent: Int

    public init(chapter: Int = 0, block: Int = 0, percent: Int = 0) {
        self.chapter = chapter
        self.block = block
        self.percent = percent
    }
}

public struct ReaderBook: Codable, Equatable, Sendable, Identifiable {
    public let id: UUID
    public let title: String
    public var position: ReaderPosition
    public var lastOpened: Date
    public var marks: [ReaderMark]?
}

public struct ReaderDocument: Equatable, Sendable {
    public let book: ReaderBook
    public let chapters: [ReaderChapter]

    public init(book: ReaderBook, chapters: [ReaderChapter]) {
        self.book = book
        self.chapters = chapters
    }

    public init(sharedTitle: String, data: Data, reading: Components.Schemas.EbookReading) throws {
        let chapters = readerChapters(try readBookText(data))
        guard !chapters.isEmpty else { throw ReaderImportError.invalidText }
        let chapter = min(max(reading.chapter, 0), chapters.count - 1)
        let block = min(max(reading.item, 1) - 1, max(0, chapters[chapter].blocks.count - 1))
        let position = ReaderPosition(chapter: chapter, block: block, percent: reading.percent)
        self.init(book: ReaderBook(id: UUID(), title: sharedTitle, position: position,
                                   lastOpened: Date(), marks: reading.marks), chapters: chapters)
    }

    /** A read-along step skips blank lines and continues into the next chapter. */
    public func spokenPosition(startingAt start: ReaderPosition) -> ReaderPosition? {
        guard chapters.indices.contains(start.chapter) else { return nil }
        for chapter in start.chapter..<chapters.count {
            let first = chapter == start.chapter ? max(0, start.block) : 0
            let blocks = chapters[chapter].blocks
            if first >= blocks.count { continue }
            if let block = blocks[first...].firstIndex(where: isNotBlank) {
                return ReaderPosition(chapter: chapter, block: block, percent: percentage(chapter: chapter, block: block))
            }
        }
        return nil
    }

    /** How far through the book [block] of [chapter] is, from 0 to 100. */
    public func percentage(chapter: Int, block: Int) -> Int {
        var starts = [0]
        for item in chapters { starts.append(starts.last! + item.blocks.count + 1) }
        guard let total = starts.last, total > 0, chapters.indices.contains(chapter) else { return 0 }
        let last = max(0, chapters[chapter].blocks.count - 1)
        if chapter == chapters.count - 1 && block >= last { return 100 }
        return min(99, (starts[chapter] + block + 1) * 100 / total)
    }

    /** The position at the start of chapter [index], or [current] if it is already there. */
    public func select(chapter index: Int, from current: ReaderPosition) -> ReaderPosition {
        if current.chapter == index { return current }
        return ReaderPosition(chapter: index, block: 0, percent: percentage(chapter: index, block: 0))
    }
}

public enum ReaderFont: String, Codable, CaseIterable, Sendable {
    case serif
    case sansSerif
}

public enum ReaderTextSize: Int, Codable, CaseIterable, Sendable {
    case small = 16
    case medium = 20
    case large = 24
    case extraLarge = 30
}

public struct ReaderSettings: Codable, Equatable, Sendable {
    public var font: ReaderFont
    public var size: ReaderTextSize

    public init(font: ReaderFont = .serif, size: ReaderTextSize = .medium) {
        self.font = font
        self.size = size
    }
}

public enum ReaderImportError: Error, Equatable {
    case tooLarge
    case invalidText
    case libraryFull
}

/** Checks and decodes an imported plain-text book. */
public func readBookText(_ data: Data) throws -> String {
    guard data.count <= maxReaderBookBytes else { throw ReaderImportError.tooLarge }
    guard var text = String(data: data, encoding: .utf8) else { throw ReaderImportError.invalidText }
    if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
    let allowedControls: Set<Unicode.Scalar> = ["\t", "\r", "\n", "\u{0C}"]
    let hasControl = text.unicodeScalars.contains { scalar in
        scalar.properties.generalCategory == .control && !allowedControls.contains(scalar)
    }
    guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !hasControl else {
        throw ReaderImportError.invalidText
    }
    return text
}

/** A display title from a file name. */
public func readerTitle(_ name: String) -> String {
    var title = String(name.unicodeScalars.filter { $0.properties.generalCategory != .control })
        .trimmingCharacters(in: .whitespacesAndNewlines)
    if let suffix = [".txt", ".epub", ".pdf"].first(where: { title.lowercased().hasSuffix($0) }) {
        title.removeLast(suffix.count)
    }
    title = String(title.prefix(maxTitleLength)).trimmingCharacters(in: .whitespacesAndNewlines)
    return title.isEmpty ? "Untitled" : title
}

private let chapterHeading = try! NSRegularExpression(
    pattern: #"^(?:#{1,6}\s+)?(?:chapter|part|book)\s+(?:\d+|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten)(?:[\s.:–—-].*)?$"#,
    options: [.caseInsensitive]
)

private func isHeading(_ line: String) -> Bool {
    line.count <= maxTitleLength
        && chapterHeading.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)) != nil
}

/** Splits a book into chapters at lines such as "Chapter 3" or "Part IV". */
public func readerChapters(_ text: String) -> [ReaderChapter] {
    var chapters: [ReaderChapter] = []
    var title = "Beginning"
    var body: [String] = []
    var hasHeading = false
    let lines = text.replacingOccurrences(of: "\r\n", with: "\n").split(separator: "\n", omittingEmptySubsequences: false)
    for rawLine in lines {
        let line = String(rawLine).trimmingCharacters(in: CharacterSet(charactersIn: "\r"))
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if isHeading(trimmed) {
            if hasHeading || body.contains(where: isNotBlank) {
                chapters.append(ReaderChapter(title: title, blocks: trimmingTrailingBlank(body)))
            }
            title = String(trimmed.drop { $0 == "#" }).trimmingCharacters(in: .whitespaces)
            hasHeading = true
            body = []
        } else if !trimmed.isEmpty || body.last.map(isNotBlank) == true {
            appendBlocks(line, to: &body)
        }
    }
    if hasHeading || body.contains(where: isNotBlank) {
        chapters.append(ReaderChapter(title: title, blocks: trimmingTrailingBlank(body)))
    }
    return chapters
}

private func isNotBlank(_ text: String) -> Bool {
    !text.trimmingCharacters(in: .whitespaces).isEmpty
}

private func trimmingTrailingBlank(_ blocks: [String]) -> [String] {
    var result = blocks
    while let last = result.last, !isNotBlank(last) { result.removeLast() }
    return result
}

/** Splits a long line into blocks at a space near the limit, never inside a character. */
private func appendBlocks(_ line: String, to body: inout [String]) {
    var rest = Substring(line)
    while rest.prefix(maxBlockLength + 1).count > maxBlockLength {
        let limit = rest.index(rest.startIndex, offsetBy: maxBlockLength)
        let head = rest[..<limit]
        var end = limit
        if let space = head.lastIndex(of: " "), head.distance(from: head.startIndex, to: space) >= maxBlockLength / 2 {
            end = rest.index(after: space)
        }
        body.append(String(rest[..<end]))
        rest = rest[end...]
    }
    body.append(String(rest))
}

/** A book on a shelf, with its volume number when it belongs to a series. */
public struct ReaderSpine: Equatable, Sendable {
    public let book: ReaderBook
    public let volume: Int?
}

public struct ReaderShelfGroup: Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let books: [ReaderSpine]
}

private let seriesName = try! NSRegularExpression(
    pattern: #"^(.+?)[\s_.-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]+(\d+)(?:$|[\s_.:-])"#,
    options: [.caseInsensitive]
)

/** Groups books into one shelf of standalone books and one shelf per series. */
public func readerShelves(_ books: [ReaderBook]) -> [ReaderShelfGroup] {
    var series: [String: [ReaderSpine]] = [:]
    var names: [String: String] = [:]
    var standalone: [ReaderSpine] = []
    for book in books {
        let range = NSRange(book.title.startIndex..., in: book.title)
        guard let match = seriesName.firstMatch(in: book.title, range: range),
              let nameRange = Range(match.range(at: 1), in: book.title),
              let volumeRange = Range(match.range(at: 2), in: book.title),
              let volume = Int(book.title[volumeRange])
        else {
            standalone.append(ReaderSpine(book: book, volume: nil))
            continue
        }
        let name = book.title[nameRange]
            .trimmingCharacters(in: .whitespaces)
            .trimmingCharacters(in: CharacterSet(charactersIn: "-._"))
            .trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else {
            standalone.append(ReaderSpine(book: book, volume: nil))
            continue
        }
        let key = name.lowercased()
        if names[key] == nil { names[key] = name }
        series[key, default: []].append(ReaderSpine(book: book, volume: volume))
    }
    var groups: [ReaderShelfGroup] = []
    if !standalone.isEmpty {
        groups.append(ReaderShelfGroup(
            id: "", title: "Bookshelf",
            books: standalone.sorted { $0.book.title.lowercased() < $1.book.title.lowercased() }
        ))
    }
    for key in series.keys.sorted() {
        let spines = series[key]!.sorted { ($0.volume ?? 0) < ($1.volume ?? 0) }
        groups.append(ReaderShelfGroup(id: key, title: names[key]!, books: spines))
    }
    return groups
}
