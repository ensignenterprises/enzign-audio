import Foundation

/** The word tables of tools/kokoro-english.tsv, which the Kotlin narrator reads too. */
public struct EnglishTables: Sendable {
    private var lists: [String: Set<String>] = [:]
    private var rows: [String: [String: [String]]] = [:]
    private var order: [String: [String]] = [:]

    public init(_ text: String) {
        for line in text.split(separator: "\n") where !line.hasPrefix("#") {
            let columns = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            if columns.count == 2 {
                lists[columns[0], default: []].formUnion(columns[1].split(separator: " ").map(String.init))
            } else if columns.count > 2 {
                rows[columns[0], default: [:]][columns[1]] = Array(columns.dropFirst(2))
                order[columns[0], default: []].append(columns[1])
            }
        }
    }

    func has(_ table: String, _ word: String?) -> Bool {
        guard let word else { return false }
        return lists[table]?.contains(word) == true
    }

    func row(_ table: String, _ word: String) -> [String]? { rows[table]?[word] }

    func value(_ table: String, _ word: String) -> String? { row(table, word)?.first }

    /** The first column of a table, as it is ordered in the file. */
    func keys(_ table: String) -> [String] { order[table] ?? [] }
}

/**
 A dictionary searched in the sorted file it comes from.
 As a map, a quarter of a million words would take a phone tens of megabytes.
 */
public struct SoundTable: Sendable {
    private let data: Data

    public init(_ data: Data) { self.data = data }

    init(_ words: [String: String]) {
        let lines = words.sorted { $0.key.utf8.lexicographicallyPrecedes($1.key.utf8) }
        self.init(Data(lines.map { "\($0.key)\t\($0.value)\n" }.joined().utf8))
    }

    subscript(word: String) -> String? {
        let key = Array(word.utf8)
        return data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            var low = 0
            var high = bytes.count
            while low < high {
                var start = (low + high) / 2
                while start > low && bytes[start - 1] != 10 { start -= 1 }
                var end = start
                while end < bytes.count && bytes[end] != 10 { end += 1 }
                let order = Self.compare(key, bytes, start)
                if order == 0 { return String(decoding: bytes[(start + key.count + 1)..<end], as: UTF8.self) }
                if order < 0 { high = start } else { low = end + 1 }
            }
            return nil
        }
    }

    private static func compare(_ key: [UInt8], _ bytes: UnsafeRawBufferPointer, _ start: Int) -> Int {
        for index in 0...key.count {
            let wanted = index < key.count ? Int(key[index]) : -1
            let found = bytes[start + index] == 9 ? -1 : Int(bytes[start + index])
            if wanted != found { return wanted - found }
            if wanted < 0 { break }
        }
        return 0
    }
}
