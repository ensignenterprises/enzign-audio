import EnzignAPI
import Foundation

public typealias ReaderMark = Components.Schemas.EbookMark

public let maxReaderBookBytes = 8 * 1024 * 1024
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
    private var savedWord: Int?

    public var offset: Int { savedWord ?? 0 }

    private enum CodingKeys: String, CodingKey {
        case chapter, block, percent
        case savedWord = "offset"
    }

    public init(chapter: Int = 0, block: Int = 0, offset: Int = 0, percent: Int = 0) {
        self.chapter = chapter
        self.block = block
        self.percent = percent
        self.savedWord = offset == 0 ? nil : offset
    }
}

public struct ReaderBook: Codable, Equatable, Sendable, Identifiable {
    public let id: UUID
    public let title: String
    public var position: ReaderPosition
    public var lastOpened: Date
    public var marks: [ReaderMark]?
    public var bookmarks: [ReaderBookmark]?
    public var sizeBytes: Int64?

    public init(id: UUID, title: String, position: ReaderPosition, lastOpened: Date,
                marks: [ReaderMark]? = nil, sizeBytes: Int64? = nil) {
        self.id = id
        self.title = title
        self.position = position
        self.lastOpened = lastOpened
        self.marks = marks
        self.sizeBytes = sizeBytes
    }
}

public struct ReaderDocument: Equatable, Sendable {
    public let book: ReaderBook
    public let chapters: [ReaderChapter]

    public let words: ReaderWordIndex
    public let author: String?

    public init(book: ReaderBook, chapters: [ReaderChapter]) {
        self.book = book
        self.chapters = chapters
        self.words = ReaderWordIndex(chapters: chapters)
        self.author = readerAuthor(chapters.first?.blocks ?? [])
    }

    public init(sharedTitle: String, data: Data, reading: Components.Schemas.EbookReading) throws {
        let chapters = readerChapters(try readBookText(data))
        guard !chapters.isEmpty else { throw ReaderImportError.invalidText }
        let position = ReaderPosition(chapter: max(0, reading.chapter), block: max(0, reading.item) - 1,
                                      offset: reading.offset, percent: reading.percent)
        self.init(book: ReaderBook(id: UUID(), title: sharedTitle, position: position,
                                   lastOpened: Date(), marks: reading.marks, sizeBytes: Int64(data.count)), chapters: chapters)
    }

    public static func == (left: ReaderDocument, right: ReaderDocument) -> Bool {
        left.book == right.book && left.chapters == right.chapters
    }

    public func percentage(chapter: Int, block: Int) -> Int {
        words.position(chapter: chapter, block: block).percent
    }

    public func select(chapter index: Int, from current: ReaderPosition) -> ReaderPosition {
        if current.chapter == index { return current }
        return words.position(chapter: index, block: -1)
    }
}

public enum ReaderFont: String, Codable, CaseIterable, Sendable {
    case serif
    case sansSerif
}

/** The four sizes older versions know. The nearest one is still written, so going back to such a version works. */
enum ReaderTextSize: Int, Codable, CaseIterable, Sendable {
    case small = 16
    case medium = 20
    case large = 24
    case extraLarge = 30

    static func nearest(_ points: Int) -> ReaderTextSize {
        allCases.min { abs($0.rawValue - points) < abs($1.rawValue - points) } ?? .medium
    }
}

public struct ReaderSettings: Codable, Equatable, Sendable {
    public var font: ReaderFont
    private var size: ReaderTextSize
    private var points: Int?
    private var dimPreviouslyRead: Bool?
    private var guide: Bool?

    /** The screen while a book is open, in percent. Nil leaves it to the device. */
    public var brightness: Int?
    private var arrangement: ReaderLayout?

    public var layout: ReaderLayout {
        get { arrangement ?? .standard }
        set { arrangement = newValue == .standard ? nil : newValue }
    }

    /** Dims everything but the lines being read. */
    public var lineGuide: Bool {
        get { guide ?? false }
        set { guide = newValue ? true : nil }
    }

    public var dimRead: Bool {
        get { dimPreviouslyRead ?? true }
        set { dimPreviouslyRead = newValue ? nil : false }
    }

    public static let textSizes = 14...48

    public var textSize: Int {
        get { points ?? size.rawValue }
        set {
            points = newValue
            size = .nearest(newValue)
        }
    }

    public init(font: ReaderFont = .serif, textSize: Int = 20) {
        self.font = font
        size = .nearest(textSize)
        points = textSize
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
    let lines = text.replacingOccurrences(of: "\r\n", with: "\n")
        .replacingOccurrences(of: "\r", with: "\n").split(separator: "\n", omittingEmptySubsequences: false)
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
    let utf16 = line as NSString
    var start = 0
    while utf16.length - start > maxBlockLength {
        let limit = start + maxBlockLength
        let space = utf16.range(of: " ", options: .backwards, range: NSRange(location: start, length: maxBlockLength + 1))
        let end: Int
        if space.location != NSNotFound && space.location - start >= maxBlockLength / 2 {
            end = space.location + 1
        } else {
            let unit = utf16.character(at: limit)
            end = (0xDC00...0xDFFF).contains(unit) ? limit - 1 : limit
        }
        body.append(utf16.substring(with: NSRange(location: start, length: end - start)))
        start = end
    }
    body.append(utf16.substring(from: start))
}

private let byline = try! NSRegularExpression(pattern: #"(?:author:\s*|by\s+)(.{1,120})"#, options: [.caseInsensitive])

public func readerAuthor(_ opening: [String]) -> String? {
    for line in opening.prefix(12) {
        let text = line.trimmingCharacters(in: .whitespacesAndNewlines) as NSString
        let range = NSRange(location: 0, length: text.length)
        if let match = byline.firstMatch(in: text as String, range: range), match.range == range {
            return text.substring(with: match.range(at: 1))
        }
    }
    return nil
}
