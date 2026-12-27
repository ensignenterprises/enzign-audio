import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/**
 Counts the pages of a chapter from the length of its text. The page lays out only the paragraphs near the screen, so
 the real height isn't known. The same screen and text size always give the same numbers.
 */
public struct ReaderPages: Equatable, Sendable {
    /** Lines above each block, title first, and the whole height last. */
    private let lines: [Double]
    private let linesPerPage: Double
    public let count: Int

    /** `gap` is the space between paragraphs, and `blank` the height of an empty one, both in lines. */
    public init(chapter: ReaderChapter, textSize: Int, charactersPerLine: Double, linesPerPage: Double, gap: Double, blank: Double) {
        let perLine = max(1, charactersPerLine), title = Double(textSize + 8) / Double(textSize)
        var above = [0, (Double(chapter.title.count) * title / perLine).rounded(.up) * title + gap]
        for text in chapter.blocks {
            let height = text.allSatisfy(\.isWhitespace) ? blank : (Double(text.count) / perLine).rounded(.up)
            above.append(above[above.count - 1] + height + gap)
        }
        lines = above
        self.linesPerPage = max(1, linesPerPage)
        count = max(1, Int((above[above.count - 1] / self.linesPerPage).rounded(.up)))
    }

    /** The page, from 1, whose top is `part` of the way through `block`. Block -1 is the title. */
    public func page(block: Int, part: Double) -> Int {
        let at = min(max(0, block + 1), lines.count - 2)
        let above = lines[at] + (lines[at + 1] - lines[at]) * part
        return min(max(1, Int((above / linesPerPage).rounded()) + 1), count)
    }
}

/** Minutes a usual reader takes for `words`, at least one. */
public func readingMinutes(words: Int) -> Int { max(1, Int((Double(words) / 230).rounded(.up))) }

/** The line guide: two lines at a time, from the lines that are entirely on screen. */
public enum ReaderGuide {
    private static let size = 2

    static func line(_ lines: [ClosedRange<CGFloat>], top: CGFloat) -> Int {
        lines.firstIndex { $0.lowerBound >= top - 1 } ?? lines.count - 1
    }

    /** What the guide leaves bright. */
    public static func band(_ lines: [ClosedRange<CGFloat>], top: CGFloat) -> ClosedRange<CGFloat>? {
        guard !lines.isEmpty else { return nil }
        let at = line(lines, top: top)
        return lines[at].lowerBound...lines[min(at + size - 1, lines.count - 1)].upperBound
    }

    /** Moves past the lines the guide is on. Nil when they are the last on this page. */
    public static func next(_ lines: [ClosedRange<CGFloat>], top: CGFloat, forward: Bool) -> CGFloat? {
        guard !lines.isEmpty else { return nil }
        let at = line(lines, top: top)
        if forward { return at + size < lines.count ? lines[at + size].lowerBound : nil }
        return at > 0 ? lines[max(0, at - size)].lowerBound : nil
    }
}
