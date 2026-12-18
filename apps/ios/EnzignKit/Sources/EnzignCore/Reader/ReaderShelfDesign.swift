import Foundation

public struct ReaderSpine: Equatable, Sendable {
    public let book: ReaderBook
    public let volume: Int?
}

public struct ReaderShelfGroup: Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let books: [ReaderSpine]
}

public struct ReaderSeries: Equatable, Sendable {
    public let name: String
    public let volume: Int
}

private let volumeFirst = try! NSRegularExpression(
    pattern: #"^vol(?:ume)?\.?\s*(\d+|[ivxlcdm]+)\s*[—–:-]+\s*(.+)$"#, options: [.caseInsensitive]
)
private let volumeLast = try! NSRegularExpression(
    pattern: #"^(.+?)[\s,_.:-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]*(\d+|[ivxlcdm]+)$"#, options: [.caseInsensitive]
)
private let romanDigits: [Character: Int] = ["I": 1, "V": 5, "X": 10, "L": 50, "C": 100, "D": 500, "M": 1000]

public func readerSeries(_ title: String) -> ReaderSeries? {
    let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
    let text = trimmed as NSString
    let range = NSRange(location: 0, length: text.length)
    let name: String
    let number: String
    if let first = volumeFirst.firstMatch(in: trimmed, range: range) {
        name = text.substring(with: first.range(at: 2))
        number = text.substring(with: first.range(at: 1))
    } else if let last = volumeLast.firstMatch(in: trimmed, range: range) {
        name = text.substring(with: last.range(at: 1))
        number = text.substring(with: last.range(at: 2))
    } else { return nil }
    let digits = number.uppercased().compactMap { romanDigits[$0] }
    let volume = Int(number) ?? digits.enumerated().reduce(0) { result, pair in
        let (index, digit) = pair
        return result + (index + 1 < digits.count && digit < digits[index + 1] ? -digit : digit)
    }
    return (1...999).contains(volume) ? ReaderSeries(name: name, volume: volume) : nil
}

public func readerShelves(_ books: [ReaderBook]) -> [ReaderShelfGroup] {
    let entries = books.map { ($0, readerSeries($0.title)) }
    let numbered = entries.compactMap { book, series in series.map { ($0, book) } }
    let grouped = Dictionary(grouping: numbered, by: { $0.0.name.lowercased() })
    var shelves: [ReaderShelfGroup] = grouped.keys.sorted().compactMap { key in
        guard let group = grouped[key], group.count > 1, let name = group.first?.0.name else { return nil }
        let spines = group.sorted { $0.0.volume < $1.0.volume }.map { ReaderSpine(book: $0.1, volume: $0.0.volume) }
        return ReaderShelfGroup(id: key, title: name, books: spines)
    }
    let rest = entries.compactMap { book, series -> ReaderSpine? in
        if let series, (grouped[series.name.lowercased()]?.count ?? 0) > 1 { return nil }
        return ReaderSpine(book: book, volume: nil)
    }
    if !rest.isEmpty { shelves.append(ReaderShelfGroup(id: "", title: "Books", books: rest)) }
    return shelves
}

public enum ReaderCoverStyle: Int, Sendable, CaseIterable { case cloth, paper, bands, leather }

public func readerCoverHash(_ title: String) -> UInt32 {
    title.utf16.reduce(2_166_136_261) { ($0 ^ UInt32($1)) &* 16_777_619 }
}

public func readerCoverStyle(_ title: String) -> ReaderCoverStyle {
    ReaderCoverStyle.allCases[Int(readerCoverHash(title) % 4)]
}

public func readerSpineWidth(_ book: ReaderBook) -> Int {
    guard let bytes = book.sizeBytes, bytes > 0 else { return 30 + Int(readerCoverHash(book.title) % 18) }
    return min(52, max(24, Int((16 + sqrt(Double(bytes) / 6) / 16).rounded())))
}

public func readerSpineHeight(_ book: ReaderBook) -> Int {
    176 + Int(readerCoverHash(book.title) % 23)
}
