import Foundation

private let printedLines = 30...160
private let fullLine = 0.7
private let shortestBrokenLine = 25
private let longestPassage = 2000
/** Keeps a file without any punctuation from becoming one passage. */
private let joiningLimit = 20_000
private let longestPageNumber = 4
private let finished = try! NSRegularExpression(pattern: #"[.!?…:;。！？]["'”’)\]]*$"#)
private let bullet = try! NSRegularExpression(pattern: #"^(?:[•*·▪–—-]\s|\(?\d{1,3}[.)]\s)"#)

private func matches(_ pattern: NSRegularExpression, _ text: String) -> Bool {
    pattern.firstMatch(in: text, range: NSRange(location: 0, length: text.utf16.count)) != nil
}

private func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

private func startsLowercase(_ text: String) -> Bool { trimmed(text).first?.isLowercase == true }

/** The usual line length of a chapter whose paragraphs are broken into printed lines, or 0. */
func printedLineWidth(_ blocks: [String]) -> Int {
    let lines = blocks.map(trimmed).filter { !$0.isEmpty }
    guard lines.count >= 4 else { return 0 }
    let width = lines.map(\.utf16.count).sorted()[(lines.count - 1) * 9 / 10]
    guard printedLines.contains(width) else { return 0 }
    let full = lines.filter { Double($0.utf16.count) >= Double(width) * fullLine }
    let broken = full.filter { !matches(finished, $0) }.count
    return full.count * 5 >= lines.count * 2 && broken * 2 >= full.count ? width : 0
}

/** Text that is read without a halt: a paragraph, even when the book stores it as several lines. */
public struct NarrationPassage: Sendable {
    private struct Part: Sendable {
        let block: ReaderPosition
        let start: Int
        let words: [NSRange]
    }

    public let text: String
    /** The last passage of a chapter, or its title. */
    public let endsSection: Bool
    public let ranges: [NSRange]
    /** The first word to read. */
    public let startWord: Int
    /** The block to continue with, or nil at the end of the book. */
    public let next: ReaderPosition?
    private let parts: [Part]

    init(_ blocks: [(position: ReaderPosition, text: String)], next: ReaderPosition?, endsSection: Bool) {
        var joined = ""
        var parts: [Part] = []
        for (index, block) in blocks.enumerated() {
            if index > 0 {
                while joined.last?.isWhitespace == true { joined.removeLast() }
                // "beau-" and "tiful" are one word. The parts of "well-known" still sound right as one.
                if joined.hasSuffix("-") && splitsWord(blocks[index - 1].text, block.text) {
                    joined.removeLast()
                } else {
                    joined += " "
                }
            }
            parts.append(Part(block: block.position, start: joined.utf16.count, words: readerWords(block.text)))
            joined += block.text
        }
        text = joined
        ranges = readerWords(text)
        startWord = blocks.first?.position.offset ?? 0
        self.next = next
        self.parts = parts
        self.endsSection = endsSection
    }

    /** The UTF-16 offset of the first word to read, or nil when there is none. */
    public var startCharacter: Int? { ranges.indices.contains(startWord) ? ranges[startWord].location : nil }

    /** The word at an offset of [text] as the book counts it: chapter, block and word. */
    public func place(_ character: Int) -> ReaderPosition {
        guard let part = parts.last(where: { $0.start <= character }) ?? parts.first else { return ReaderPosition() }
        return ReaderPosition(chapter: part.block.chapter, block: part.block.block,
                              offset: readerWord(at: character - part.start, in: part.words))
    }
}

private func splitsWord(_ line: String, _ next: String) -> Bool {
    trimmed(line).dropLast().last?.isLetter == true && startsLowercase(next)
}

public extension ReaderWordIndex {
    /** Joins the lines that belong to the paragraph at a position and drops page numbers between them. */
    func passage(at start: ReaderPosition) -> NarrationPassage {
        let width = lineWidth(chapter: start.chapter)
        var blocks = [(position: start, text: text(chapter: start.chapter, block: start.block))]
        var length = blocks[0].text.utf16.count
        var next = nextNarrationBlock(after: start)
        while let at = next {
            let text = text(chapter: at.chapter, block: at.block)
            if width > 0 && at.chapter == start.chapter && isPageNumber(text) {
                next = nextNarrationBlock(after: at)
                continue
            }
            let line = blocks[blocks.count - 1]
            guard continues(line.position, line.text, to: at, text, width: width, length: length) else { break }
            blocks.append((at, text))
            length += text.utf16.count
            next = nextNarrationBlock(after: at)
        }
        return NarrationPassage(blocks, next: next, endsSection: start.block < 0 || next?.chapter != start.chapter)
    }
}

private func isPageNumber(_ text: String) -> Bool {
    let text = trimmed(text)
    return (1...longestPageNumber).contains(text.count) && text.allSatisfy(isDigit)
}

extension ReaderWordIndex {
    /** Whether the first word of a block is in the middle of a sentence that began on the line before. */
    func runsOnInto(_ block: ReaderPosition) -> Bool {
        guard block.block > 0 else { return false }
        let line = position(chapter: block.chapter, block: block.block - 1)
        let text = text(chapter: line.chapter, block: line.block)
        return !matches(finished, trimmed(text)) && continues(
            line, text, to: block, self.text(chapter: block.chapter, block: block.block),
            width: lineWidth(chapter: block.chapter), length: 0
        )
    }
}

private func continues(_ at: ReaderPosition, _ line: String, to next: ReaderPosition, _ following: String,
                       width: Int, length: Int) -> Bool {
    guard length <= joiningLimit, at.block >= 0, at.chapter == next.chapter, !readerWords(line).isEmpty, !matches(bullet, following) else { return false }
    let text = trimmed(line)
    let adjacent = next.block == at.block + 1
    // The importer divides very long paragraphs after a space.
    if adjacent && line.utf16.count > 480 && line.hasSuffix(" ") { return true }
    let ended = matches(finished, text)
    let full = width > 0 && Double(text.utf16.count) >= Double(width) * fullLine
    // A sentence can run on over a page break.
    if !ended && startsLowercase(following) && text.utf16.count >= shortestBrokenLine { return adjacent || full }
    return adjacent && full && (!ended || length < longestPassage)
}
