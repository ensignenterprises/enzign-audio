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
}

/** The text around a find, in the parts before, in and after it. */
public struct ReaderSnippet: Equatable, Sendable {
    public var before = ""
    public var match = ""
    public var after = ""
}

/**
 Finds words and phrases in a book, on this device. Every word of the book becomes a number, so a phrase is found across
 line breaks and whatever its capitals, accents and punctuation are. The Compose reader does the same.
 */
public final class ReaderSearch: Sendable {
    private static let maxTerms = 40, maxClose = 50, enough = 0.6, wordsBefore = 6, wordsAfter = 14
    private let index: ReaderWordIndex
    private let vocabulary: [String: Int]
    private let spelled: [String]
    private let words: [Int32]
    private let counts: [Int]
    /** Where each chapter starts, and the end of the last. */
    private let edges: [Int]

    public init(_ document: ReaderDocument) {
        var vocabulary: [String: Int] = [:], spelled: [String] = [], counts: [Int] = [], words: [Int32] = []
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
                        counts.append(0)
                    }
                    counts[id] += 1
                    words.append(Int32(id))
                }
            }
        }
        index = document.words
        edges = document.chapters.indices.map(document.words.chapterStart) + [document.words.total]
        self.vocabulary = vocabulary
        self.spelled = spelled
        self.counts = counts
        self.words = words
    }

    private var chapters: [Range<Int>] { zip(edges, edges.dropFirst()).map { $0..<$1 } }

    public func find(_ query: String) -> ReaderFinds {
        let text = query as NSString
        let terms = readerWords(query).prefix(Self.maxTerms).map { searchWord(text.substring(with: $0)) }.filter { !$0.isEmpty }
        guard let last = terms.last else { return ReaderFinds(query: query, finds: []) }
        // The last word may still be half typed.
        var finds = phrase(terms, last: spelled.map { $0.hasPrefix(last) })
        if finds.isEmpty, terms.count == 1 { finds = phrase(terms, last: spelled.map { $0.contains(last) }) }
        if !finds.isEmpty || terms.count == 1 { return ReaderFinds(query: query, finds: finds) }
        return ReaderFinds(query: query, finds: close(terms), exact: false)
    }

    private func phrase(_ terms: [String], last: [Bool]) -> [ReaderFind] {
        let first = terms.dropLast().compactMap { vocabulary[$0] }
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
    private func close(_ phrase: [String]) -> [ReaderFind] {
        var terms: [String] = []
        for word in phrase where !terms.contains(word) { terms.append(word) }
        // The last one typed can also be an earlier word again.
        let typed = phrase[phrase.count - 1], last = terms.firstIndex(of: typed) ?? 0
        var termOf = spelled.map { $0.hasPrefix(typed) ? last : -1 }
        for (term, word) in terms.enumerated() { if let id = vocabulary[word] { termOf[id] = term } }

        var found = terms.map { _ in 0 }
        for (word, term) in termOf.enumerated() where term >= 0 { found[term] += counts[word] }
        let weight = { (count: Int) in log(1 + Double(self.words.count) / Double(count)) }
        let known = found.filter { $0 > 0 }.map(weight)
        guard known.count >= 2 else { return [] }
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
        return ranked.prefix(Self.maxClose).map(\.element.find)
    }

    public func snippet(_ find: ReaderFind) -> ReaderSnippet {
        let chapter = index.position(ofWord: find.word).chapter
        // The title is listed on its own, so the text starts after it.
        let body = index.wordNumber(index.position(chapter: chapter, block: 0))
        let begin = body <= find.word ? body : edges[chapter]
        let from = max(begin, find.word - Self.wordsBefore)
        let to = min(edges[chapter + 1], find.words.upperBound + Self.wordsAfter)
        var snippet = ReaderSnippet(before: from > begin ? "…" : "")
        for block in index.position(ofWord: from).block...index.position(ofWord: to - 1).block {
            guard let shown = index.words(from..<to, chapter: chapter, block: block) else { continue }
            let text = index.text(chapter: chapter, block: block) as NSString, ranges = readerWords(text as String)
            let filled = CharacterSet.whitespaces.inverted, whole = shown.upperBound == ranges.count
            let start = shown.lowerBound == 0 ? text.rangeOfCharacter(from: filled).location : ranges[shown.lowerBound].location
            let end = whole ? NSMaxRange(text.rangeOfCharacter(from: filled, options: .backwards))
                : NSMaxRange(ranges[shown.upperBound - 1])
            let match = index.words(find.words, chapter: chapter, block: block)
            // A block without the match is entirely before or after it.
            let split = index.wordNumber(index.position(chapter: chapter, block: block)) < find.word ? end : start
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
