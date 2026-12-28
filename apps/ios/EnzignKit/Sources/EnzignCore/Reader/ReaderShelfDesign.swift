import Foundation

public struct ReaderSpine: Equatable, Sendable {
    public let book: ReaderBook
    public let volume: Int?
    public let part: Int?
    /** The title without its volume and part. */
    public let name: String

    public init(_ book: ReaderBook) {
        self.init(book, readerSeries(book.title))
    }

    init(_ book: ReaderBook, _ series: ReaderSeries?) {
        self.book = book
        volume = series?.volume
        part = series?.part
        name = series?.name ?? book.title
    }
}

public struct ReaderShelfGroup: Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let books: [ReaderSpine]
}

public struct ReaderSeries: Equatable, Sendable {
    public let name: String
    public let volume: Int
    public var part: Int?
}

private let volumeFirst = try! NSRegularExpression(
    pattern: #"^vol(?:ume)?\.?\s*(\d+|[ivxlcdm]+)\s*[—–:-]+\s*(.+)$"#, options: [.caseInsensitive]
)
private let volumeLast = try! NSRegularExpression(
    pattern: #"^(.+?)[\s,_.:-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]*(\d+|[ivxlcdm]+)$"#, options: [.caseInsensitive]
)
private let partLast = try! NSRegularExpression(
    pattern: #"^(.+?)[\s,_.:(—–-]+part[\s_.-]*(\d+|[ivxlcdm]+)(?:\s+of\s+\d+)?\)?$"#, options: [.caseInsensitive]
)
private let romanDigits: [Character: Int] = ["I": 1, "V": 5, "X": 10, "L": 50, "C": 100, "D": 500, "M": 1000]

public func readerSeries(_ title: String) -> ReaderSeries? {
    let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
    let text = trimmed as NSString
    // "Vol. 7 — Name - Part 1 of 2" is volume 7 of Name, not a series called "Name - Part 1 of 2".
    if let split = partLast.firstMatch(in: trimmed, range: NSRange(location: 0, length: text.length)),
       var series = numberedSeries(text.substring(with: split.range(at: 1))) {
        let part = seriesNumber(text.substring(with: split.range(at: 2)))
        if (1...99).contains(part) {
            series.part = part
            return series
        }
    }
    return numberedSeries(trimmed)
}

private func numberedSeries(_ title: String) -> ReaderSeries? {
    let text = title as NSString
    let range = NSRange(location: 0, length: text.length)
    let name: String
    let number: String
    if let first = volumeFirst.firstMatch(in: title, range: range) {
        name = text.substring(with: first.range(at: 2))
        number = text.substring(with: first.range(at: 1))
    } else if let last = volumeLast.firstMatch(in: title, range: range) {
        name = text.substring(with: last.range(at: 1))
        number = text.substring(with: last.range(at: 2))
    } else { return nil }
    let volume = seriesNumber(number)
    return (1...999).contains(volume) ? ReaderSeries(name: name, volume: volume) : nil
}

private func seriesNumber(_ number: String) -> Int {
    let digits = number.uppercased().compactMap { romanDigits[$0] }
    return Int(number) ?? digits.enumerated().reduce(0) { result, pair in
        let (index, digit) = pair
        return result + (index + 1 < digits.count && digit < digits[index + 1] ? -digit : digit)
    }
}

public func readerShelves(_ books: [ReaderBook]) -> [ReaderShelfGroup] {
    let entries = books.map { ($0, readerSeries($0.title)) }
    let numbered = entries.compactMap { book, series in series.map { ($0, book) } }
    let grouped = Dictionary(grouping: numbered, by: { $0.0.name.lowercased() })
    var shelves: [ReaderShelfGroup] = grouped.keys.sorted().compactMap { key in
        guard let group = grouped[key], group.count > 1, let name = group.first?.0.name else { return nil }
        let spines = group.sorted { ($0.0.volume, $0.0.part ?? 0) < ($1.0.volume, $1.0.part ?? 0) }.map { ReaderSpine($0.1, $0.0) }
        return ReaderShelfGroup(id: key, title: name, books: spines)
    }
    let rest = entries.compactMap { book, series -> ReaderSpine? in
        if let series, (grouped[series.name.lowercased()]?.count ?? 0) > 1 { return nil }
        return ReaderSpine(book, series)
    }
    if !rest.isEmpty { shelves.append(ReaderShelfGroup(id: "", title: "Books", books: rest)) }
    return shelves
}

public func readerCoverHash(_ title: String) -> UInt32 {
    title.utf16.reduce(2_166_136_261) { ($0 ^ UInt32($1)) &* 16_777_619 }
}

/** Volumes need room for their number; other books are as thick as their text is long. */
public func readerSpineWidth(_ entry: ReaderSpine) -> Int {
    var width = 30 + Int(readerCoverHash(entry.book.title) % 18)
    if let bytes = entry.book.sizeBytes, bytes > 0 {
        width = min(52, max(24, Int((16 + sqrt(Double(bytes) / 6) / 16).rounded())))
    }
    return entry.volume == nil ? width : max(37, width)
}

/** The volumes of a set are nearly the same height. */
public func readerSpineHeight(_ entry: ReaderSpine) -> Int {
    entry.volume.map { 177 + $0 * 5 % 4 } ?? 164 + Int(readerCoverHash(entry.book.title) % 25)
}

/** Fills each shelf before starting the next. */
public func readerShelfRows(_ books: [ReaderSpine], available: Double) -> [[ReaderSpine]] {
    var rows: [[ReaderSpine]] = [[]]
    var used = 0
    for entry in books {
        let width = readerSpineWidth(entry) + 1
        if !rows[rows.count - 1].isEmpty, Double(used + width) > available {
            rows.append([])
            used = 0
        }
        rows[rows.count - 1].append(entry)
        used += width
    }
    return rows
}

/** The last book on a shelf with room to spare leans on the others, unless it belongs to a set. */
public func readerLastBookLeans(_ row: [ReaderSpine], available: Double) -> Bool {
    row.count > 2 && row.last?.volume == nil
        && available - Double(row.reduce(0) { $0 + readerSpineWidth($1) + 1 }) > 40
}

/** The two books with photographs of an original copy, by the name on their spine. */
public enum ReaderOriginal: Sendable {
    case journalOfDiscourses, bookOfMormon

    public init?(name: String) {
        func matches(_ pattern: String) -> Bool {
            name.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil
        }
        if matches(#"^\s*(the )?journal of discourses\b"#) {
            self = .journalOfDiscourses
        } else if matches(#"^\s*(the )?book of mormon\s*([:;,(—–-].*)?$"#) {
            self = .bookOfMormon
        } else { return nil }
    }
}

public func readerRomanNumeral(_ number: Int) -> String {
    var rest = number
    var text = ""
    for (value, letters) in [(100, "C"), (90, "XC"), (50, "L"), (40, "XL"), (10, "X"), (9, "IX"), (5, "V"), (4, "IV"), (1, "I")] {
        while rest >= value {
            text += letters
            rest -= value
        }
    }
    return text
}
