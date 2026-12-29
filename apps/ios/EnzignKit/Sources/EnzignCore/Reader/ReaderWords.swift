import Foundation

// Keep Unicode word boundaries and UTF-16 offsets identical to the Compose reader.
private let readerWordPattern = try! NSRegularExpression(pattern: #"[\p{L}\p{M}\p{N}]+(?:['’][\p{L}\p{M}\p{N}]+)*"#)
private let sentenceEnd = try! NSRegularExpression(pattern: #"[.!?。！？]+["'’”)]*\s*$"#)

public func readerWords(_ text: String) -> [NSRange] {
    readerWordPattern.matches(in: text, range: NSRange(location: 0, length: text.utf16.count)).map(\.range)
}

public func readerWord(at character: Int, in words: [NSRange]) -> Int {
    var low = 0
    var high = words.count
    while low < high {
        let mid = (low + high) / 2
        if words[mid].location <= character { low = mid + 1 } else { high = mid }
    }
    return max(0, low - 1)
}

public struct ReaderWordIndex: Sendable {
    private let chapters: [ReaderChapter]
    private let starts: [[Int]]
    private let chapterStarts: [Int]
    private let lineWidths: [Int]

    init(chapters: [ReaderChapter]) {
        self.chapters = chapters
        lineWidths = chapters.map { printedLineWidth($0.blocks) }
        var bookStarts = [0]
        self.starts = chapters.map { chapter in
            var counts = [0]
            for text in [chapter.title] + chapter.blocks {
                let count = readerWordPattern.numberOfMatches(in: text, range: NSRange(location: 0, length: text.utf16.count))
                counts.append(counts[counts.count - 1] + count)
            }
            bookStarts.append(bookStarts[bookStarts.count - 1] + counts[counts.count - 1])
            return counts
        }
        self.chapterStarts = bookStarts
    }

    /** The usual line length of a chapter that stores printed lines, or 0 when it stores paragraphs. */
    func lineWidth(chapter: Int) -> Int { lineWidths[chapter] }

    public func text(chapter: Int, block: Int) -> String {
        block < 0 ? chapters[chapter].title : chapters[chapter].blocks[block]
    }

    public func position(chapter: Int, block: Int, offset: Int = 0) -> ReaderPosition {
        guard !chapters.isEmpty else { return ReaderPosition() }
        let chapter = min(max(0, chapter), chapters.count - 1)
        let blocks = starts[chapter]
        let block = min(max(-1, block), blocks.count - 3)
        let item = block + 1
        let offset = min(max(0, offset), max(0, blocks[item + 1] - blocks[item] - 1))
        let read = chapterStarts[chapter] + blocks[item] + offset
        let percent = read * 100 / max(1, chapterStarts[chapterStarts.count - 1])
        return ReaderPosition(chapter: chapter, block: block, offset: offset, percent: percent)
    }

    public var total: Int { chapterStarts[chapterStarts.count - 1] }

    public func chapterStart(_ chapter: Int) -> Int { chapterStarts[chapter] }

    public func chapterWords(_ chapter: Int) -> Int { starts[chapter][starts[chapter].count - 1] }

    /** Words in the book before `at`. */
    public func wordNumber(_ at: ReaderPosition) -> Int {
        chapterStarts[at.chapter] + starts[at.chapter][at.block + 1] + at.offset
    }

    /** How much of its block is before `at`. */
    public func partOfBlock(_ at: ReaderPosition) -> Double {
        let words = starts[at.chapter]
        return Double(at.offset) / Double(max(1, words[at.block + 2] - words[at.block + 1]))
    }

    /** Which words of a block are among these `words` of the book. */
    public func words(_ words: Range<Int>, chapter: Int, block: Int) -> Range<Int>? {
        let before = chapterStarts[chapter] + starts[chapter][block + 1]
        let count = starts[chapter][block + 2] - starts[chapter][block + 1]
        let first = max(0, words.lowerBound - before), end = min(count, words.upperBound - before)
        return first < end ? first..<end : nil
    }

    /** The place of the word with this number in the book. */
    public func position(ofWord word: Int) -> ReaderPosition {
        let at = min(max(0, word), max(0, total - 1))
        // Empty chapters and blank lines start at the same word as what follows them.
        let chapter = max(0, (chapterStarts.firstIndex { $0 > at } ?? 1) - 1)
        let within = at - chapterStarts[chapter]
        let item = max(0, (starts[chapter].firstIndex { $0 > within } ?? 1) - 1)
        return position(chapter: chapter, block: item - 1, offset: within - starts[chapter][item])
    }

    /** The text from `at` on, for a line in a list. */
    public func preview(_ at: ReaderPosition) -> String {
        let text = text(chapter: at.chapter, block: at.block) as NSString, words = readerWords(text as String)
        guard words.indices.contains(at.offset) else { return String((text as String).prefix(120)) }
        return String(text.substring(from: words[at.offset].location).prefix(120))
    }

    /** Where a bookmark shows. One from another copy of the book can be past the end of this one. */
    public func position(_ bookmark: ReaderBookmark) -> ReaderPosition {
        position(chapter: bookmark.chapter, block: bookmark.item - 1, offset: bookmark.offset)
    }

    public func position(_ saved: ReaderPosition) -> ReaderPosition {
        var result = position(chapter: saved.chapter, block: saved.block, offset: saved.offset)
        if saved.percent == 100 { result.percent = 100 }
        return result
    }

    public func nextBlock(after at: ReaderPosition) -> ReaderPosition? {
        if at.block + 1 < chapters[at.chapter].blocks.count {
            return position(chapter: at.chapter, block: at.block + 1)
        }
        return at.chapter + 1 < chapters.count ? position(chapter: at.chapter + 1, block: -1) : nil
    }

    /// Skip blank paragraphs while retaining chapter boundaries for the sleep timer.
    public func nextNarrationBlock(after at: ReaderPosition) -> ReaderPosition? {
        var next = nextBlock(after: at)
        while let block = next, block.block >= 0 {
            let counts = starts[block.chapter]
            let item = block.block + 1
            if counts[item + 1] > counts[item] { break }
            next = nextBlock(after: block)
        }
        return next
    }

    private func previousBlock(before at: ReaderPosition) -> ReaderPosition? {
        if at.block >= 0 { return position(chapter: at.chapter, block: at.block - 1) }
        guard at.chapter > 0 else { return nil }
        return position(chapter: at.chapter - 1, block: chapters[at.chapter - 1].blocks.count - 1)
    }

    public func skipSentence(at: ReaderPosition, forward: Bool) -> ReaderPosition {
        var block = at
        while true {
            let text = text(chapter: block.chapter, block: block.block)
            let words = readerWords(text)
            let boundaries = words.indices.filter { index in
                guard index > 0 else { return !runsOnInto(block) }
                let start = NSMaxRange(words[index - 1])
                let gap = NSRange(location: start, length: words[index].location - start)
                return sentenceEnd.numberOfMatches(in: (text as NSString).substring(with: gap), range: NSRange(location: 0, length: gap.length)) > 0
            }
            let offset: Int?
            if at == block {
                offset = forward ? boundaries.first { $0 > at.offset } : boundaries.last { $0 < at.offset }
            } else {
                offset = forward ? boundaries.first : boundaries.last
            }
            if let offset { return position(chapter: block.chapter, block: block.block, offset: offset) }
            guard let next = forward ? nextBlock(after: block) : previousBlock(before: block) else { return at }
            block = next
        }
    }
}

/** Only a deliberate scroll can supersede the requested word. */
public struct ReaderScrollRestore: Sendable {
    private var request: UUID?
    private var userScrolled = false

    public init() {}

    public mutating func begin(_ id: UUID) -> Bool {
        guard request != id else { return false }
        request = id
        userScrolled = false
        return true
    }

    public mutating func userDidScroll(canceling id: UUID) {
        request = id
        userScrolled = true
    }

    public func acceptsScrollPosition(for id: UUID) -> Bool { request == id && userScrolled }
}
