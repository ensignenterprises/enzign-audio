import Foundation

/** A passage a search found: `length` words of the book, the first of them number `word`. */
public struct ReaderFind: Equatable, Hashable, Sendable {
    public let word: Int
    public let length: Int

    public var words: Range<Int> { word..<word + length }
}

/** What a search found. Without `exact` matches these are passages that share most of the words, best first. */
public struct ReaderFinds: Equatable, Sendable {
    public let query: String
    public let finds: [ReaderFind]
    public var exact = true
    /** How much of the phrase the best passage has, from 0 to 1. */
    public var likeness = 1.0
}

/** The text around a find, in the parts before, in and after it. */
public struct ReaderSnippet: Hashable, Sendable {
    public var before = ""
    public var match = ""
    public var after = ""
}

/**
 Finds words and phrases in a book, on this device. Every word of the book becomes a number, so a phrase is found across
 line breaks and whatever its capitals, accents and punctuation are. The Compose reader does the same.
 */
public final class ReaderSearch: Sendable {
    private static let maxTerms = 40, maxClose = 50, enough = 0.6
    /** Which of the `spelled` words comes at each place in the book. */
    private let words: [Int32]
    private let spelled: [String]
    /** Where each chapter starts, and the end of the last. */
    private let edges: [Int32]

    private init(words: [Int32], spelled: [String], edges: [Int32]) {
        self.words = words
        self.spelled = spelled
        self.edges = edges
    }

    /** Reads a whole book, which takes a moment. */
    public convenience init(_ document: ReaderDocument) {
        var vocabulary: [String: Int] = [:], spelled: [String] = [], words: [Int32] = []
        words.reserveCapacity(document.words.total)
        for chapter in document.chapters {
            for text in [chapter.title] + chapter.blocks {
                let block = text as NSString
                for range in readerWords(text) {
                    let plain = searchWord(block.substring(with: range))
                    let id = vocabulary[plain] ?? spelled.count
                    if id == spelled.count {
                        vocabulary[plain] = id
                        spelled.append(plain)
                    }
                    words.append(Int32(id))
                }
            }
        }
        let edges = document.chapters.indices.map(document.words.chapterStart) + [document.words.total]
        self.init(words: words, spelled: spelled, edges: edges.map(Int32.init))
    }

    /** One pass over the few thousand different words of a book, so nothing else has to be kept for it. */
    private func numbers(_ terms: [String]) -> [String: Int] {
        let wanted = Set(terms)
        var numbers: [String: Int] = [:]
        for (number, word) in spelled.enumerated() where wanted.contains(word) { numbers[word] = number }
        return numbers
    }

    private var chapters: [Range<Int>] { zip(edges, edges.dropFirst()).map { Int($0)..<Int($1) } }

    public func find(_ query: String) -> ReaderFinds {
        let text = query as NSString
        let terms = readerWords(query).prefix(Self.maxTerms).map { searchWord(text.substring(with: $0)) }.filter { !$0.isEmpty }
        guard let last = terms.last else { return ReaderFinds(query: query, finds: []) }
        // The last word may still be half typed.
        var finds = phrase(terms, last: spelled.map { $0.hasPrefix(last) })
        if finds.isEmpty, terms.count == 1 { finds = phrase(terms, last: spelled.map { $0.contains(last) }) }
        if !finds.isEmpty || terms.count == 1 { return ReaderFinds(query: query, finds: finds) }
        let (best, likeness) = close(terms)
        return ReaderFinds(query: query, finds: best, exact: false, likeness: likeness)
    }

    private func phrase(_ terms: [String], last: [Bool]) -> [ReaderFind] {
        let numbers = numbers(terms), first = terms.dropLast().compactMap { numbers[$0] }
        guard first.count == terms.count - 1 else { return [] }
        var finds: [ReaderFind] = []
        for chapter in chapters where chapter.count >= terms.count {
            for at in chapter.lowerBound...chapter.upperBound - terms.count
            where last[Int(words[at + first.count])] && first.indices.allSatisfy({ Int(words[at + $0]) == first[$0] }) {
                finds.append(ReaderFind(word: at, length: terms.count))
            }
        }
        return finds
    }

    /** Passages with most of the words close together, for a phrase remembered a little wrong. */
    private func close(_ phrase: [String]) -> ([ReaderFind], likeness: Double) {
        var terms: [String] = []
        for word in phrase where !terms.contains(word) { terms.append(word) }
        // The last one typed can also be an earlier word again.
        let typed = phrase[phrase.count - 1], last = terms.firstIndex(of: typed) ?? 0
        var termOf = spelled.map { $0.hasPrefix(typed) ? last : -1 }
        let numbers = numbers(terms)
        for (term, word) in terms.enumerated() { if let id = numbers[word] { termOf[id] = term } }

        var counts = spelled.map { _ in 0 }, found = terms.map { _ in 0 }
        for word in words { counts[Int(word)] += 1 }
        for (word, term) in termOf.enumerated() where term >= 0 { found[term] += counts[word] }
        let weight = { (count: Int) in log(1 + Double(self.words.count) / Double(count)) }
        let known = found.filter { $0 > 0 }.map(weight)
        guard known.count >= 2 else { return ([], 0) }
        // Rare words say more than "the". One that isn't in the book counts like the others.
        let average = known.reduce(0, +) / Double(known.count)
        let weights = found.map { $0 > 0 ? weight($0) : average }
        var window = CloseWindow(weights: weights, enough: weights.reduce(0, +) * Self.enough, reach: phrase.count * 2 + 4)
        for chapter in chapters {
            for at in chapter where termOf[Int(words[at])] >= 0 { window.add(at, term: termOf[Int(words[at])]) }
            window.endChapter()
        }
        let ranked = window.best.enumerated().sorted {
            $0.element.score == $1.element.score ? $0.offset < $1.offset : $0.element.score > $1.element.score
        }
        let likeness = (ranked.first?.element.score ?? 0) / weights.reduce(0, +)
        return (ranked.prefix(Self.maxClose).map(\.element.find), likeness)
    }

    // MARK: - Files

    /** Raise it when words are split or spelled differently, so every book is read again. */
    private static let format: Int32 = 1
    private static let size = MemoryLayout<Int32>.size
    private static let header = 4 * size

    /** For `init(file:)`. Numbers, then the words with a line for each. */
    public func write(to file: URL) throws {
        let spelling = Data(spelled.joined(separator: "\n").utf8)
        var data = Data()
        for numbers in [[Self.format, Int32(edges.count), Int32(words.count), Int32(spelling.count)], edges, words] {
            numbers.withUnsafeBytes { data.append(contentsOf: $0) }
        }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try (data + spelling).write(to: file, options: .atomic)
    }

    private static func numbers(_ data: Data, at start: Int, count: Int) -> [Int32] {
        [Int32](unsafeUninitializedCapacity: count) { buffer, filled in
            data.copyBytes(to: UnsafeMutableRawBufferPointer(buffer), from: start..<start + count * size)
            filled = count
        }
    }

    /** How many edges, words and bytes of spelling a file has. Nil when it isn't there or isn't whole. */
    private static func sizes(_ file: URL) -> (edges: Int, words: Int, spelling: Int)? {
        guard let handle = try? FileHandle(forReadingFrom: file) else { return nil }
        defer { try? handle.close() }
        guard let start = try? handle.read(upToCount: header), start.count == header, let end = try? handle.seekToEnd() else { return nil }
        let sizes = numbers(start, at: 0, count: 4).map(Int.init)
        guard sizes[0] == format, sizes.allSatisfy({ $0 >= 0 }), Int(end) == header + (sizes[1] + sizes[2]) * size + sizes[3]
        else { return nil }
        return (sizes[1], sizes[2], sizes[3])
    }

    /** How many words the book in a file has, without reading it all. None in a book without text. */
    public static func wordCount(_ file: URL) -> Int? { sizes(file)?.words }

    public convenience init?(file: URL) {
        guard let sizes = Self.sizes(file), let data = try? Data(contentsOf: file) else { return nil }
        let order = Self.header + sizes.edges * Self.size, text = order + sizes.words * Self.size
        guard data.count == text + sizes.spelling else { return nil }
        let lines = data[text...].split(separator: 10, omittingEmptySubsequences: false)
        self.init(words: Self.numbers(data, at: order, count: sizes.words),
                  spelled: sizes.words == 0 ? [] : lines.map { String(decoding: $0, as: UTF8.self) },
                  edges: Self.numbers(data, at: Self.header, count: sizes.edges))
    }
}

private let wordsBefore = 6, wordsAfter = 14

public extension ReaderWordIndex {
    /** The text around a find. */
    func snippet(_ find: ReaderFind) -> ReaderSnippet {
        let chapter = position(ofWord: find.word).chapter
        // The title is listed on its own, so the text starts after it.
        let body = wordNumber(position(chapter: chapter, block: 0))
        let begin = body <= find.word ? body : chapterStart(chapter)
        let from = max(begin, find.word - wordsBefore)
        let to = min(chapterStart(chapter + 1), find.words.upperBound + wordsAfter)
        var snippet = ReaderSnippet(before: from > begin ? "…" : "")
        for block in position(ofWord: from).block...position(ofWord: to - 1).block {
            guard let shown = words(from..<to, chapter: chapter, block: block) else { continue }
            let text = self.text(chapter: chapter, block: block) as NSString, ranges = readerWords(text as String)
            let filled = CharacterSet.whitespaces.inverted, whole = shown.upperBound == ranges.count
            let start = shown.lowerBound == 0 ? text.rangeOfCharacter(from: filled).location : ranges[shown.lowerBound].location
            let end = whole ? NSMaxRange(text.rangeOfCharacter(from: filled, options: .backwards))
                : NSMaxRange(ranges[shown.upperBound - 1])
            let match = words(find.words, chapter: chapter, block: block)
            // A block without the match is entirely before or after it.
            let split = wordNumber(position(chapter: chapter, block: block)) < find.word ? end : start
            let matchStart = match.map { ranges[$0.lowerBound].location } ?? split
            let matchEnd = match.map { NSMaxRange(ranges[$0.upperBound - 1]) } ?? split
            let part = { (from: Int, to: Int) in text.substring(with: NSRange(location: from, length: to - from)) }
            let gap = ["", "…"].contains(snippet.before + snippet.match) ? "" : " "
            let lead = part(start, matchStart)
            if snippet.match.isEmpty {
                snippet.before += gap + lead
                snippet.match = part(matchStart, matchEnd)
            } else if match != nil {
                snippet.match += snippet.after + gap + lead + part(matchStart, matchEnd)
                snippet.after = ""
            } else {
                snippet.after += gap
            }
            snippet.after += part(matchEnd, end) + (whole ? "" : "…")
        }
        return snippet
    }
}

/** Slides over the words of a phrase and keeps the best passage wherever enough of them are within `reach` words. */
private struct CloseWindow {
    let weights: [Double]
    let enough: Double
    let reach: Int
    private(set) var best: [(find: ReaderFind, score: Double)] = []
    private var hits: ArraySlice<(at: Int, term: Int)> = []
    private var seen: [Int]

    init(weights: [Double], enough: Double, reach: Int) {
        self.weights = weights
        self.enough = enough
        self.reach = reach
        seen = weights.map { _ in 0 }
    }

    mutating func add(_ at: Int, term: Int) {
        hits.append((at, term))
        seen[term] += 1
        while let first = hits.first, at - first.at >= reach || seen[first.term] > 1 {
            seen[first.term] -= 1
            hits.removeFirst()
        }
        let score = weights.indices.reduce(0) { seen[$1] > 0 ? $0 + weights[$1] : $0 }
        guard score >= enough, let start = hits.first?.at else { return }
        let find = ReaderFind(word: start, length: at - start + 1)
        if let before = best.last, before.find.words.upperBound > find.word {
            if score > before.score || score == before.score && find.length < before.find.length {
                best[best.count - 1] = (find, score)
            }
        } else {
            best.append((find, score))
        }
    }

    mutating func endChapter() {
        hits = []
        seen = weights.map { _ in 0 }
    }
}

/** A word without capitals, accents, apostrophes and ligatures. */
func searchWord(_ word: String) -> String {
    let ascii = word.utf8.allSatisfy { $0 < 128 }
    let scalars = (ascii ? word : word.decomposedStringWithCompatibilityMapping).unicodeScalars.filter {
        $0 != "'" && $0 != "’" && !(0x300...0x36F).contains($0.value)
    }
    return String(String.UnicodeScalarView(scalars)).lowercased()
}
