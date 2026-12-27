import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/** One press of a page button. The identity tells two presses in a row apart. */
public struct ReaderPageTurn: Equatable, Sendable {
    public let id = UUID()
    public let forward: Bool

    public init(forward: Bool) { self.forward = forward }
}

public enum ReaderPageMove: Equatable, Sendable {
    /** The edge of the chapter: open the next or the previous one. */
    case leaveChapter
    /** Scroll until the top of this block is at `top`, measured from the top of the screen. */
    case scroll(block: Int, top: CGFloat)
    /** Line this block up with the top or the bottom of the screen. */
    case align(block: Int, toTop: Bool)
}

/** Which edges of the chapter are on screen. */
public struct ReaderChapterEdges: Equatable, Sendable {
    public var start = false
    public var end = false

    public init(start: Bool = false, end: Bool = false) {
        self.start = start
        self.end = end
    }

    /** Block -1 is the chapter title. */
    public init(frames: [Int: CGRect], height: CGFloat, lastBlock: Int) {
        start = frames[-1].map { $0.minY >= 0 } ?? false
        end = frames[lastBlock].map { $0.maxY <= height + 1 } ?? false
    }
}

/**
 * Moves one screen and keeps `overlap`, about a line, of the page before in view. The block it scrolls by is one
 * that stays near the screen, since a lazy page forgets the others.
 */
public func readerPageMove(forward: Bool, frames: [Int: CGRect], height: CGFloat, overlap: CGFloat, lastBlock: Int) -> ReaderPageMove? {
    guard height > 0 else { return nil }
    let edges = ReaderChapterEdges(frames: frames, height: height, lastBlock: lastBlock)
    if forward ? edges.end : edges.start { return .leaveChapter }
    let distance = max(height - overlap, height / 2)
    // A block exactly as tall as the screen can't be placed with a scroll anchor.
    let onScreen = frames.filter { $0.value.maxY > 0 && $0.value.minY < height }
    let visible = onScreen.filter { abs($0.value.height - height) >= 1 }
    let block = forward ? visible.max { $0.value.minY < $1.value.minY } : visible.min { $0.value.minY < $1.value.minY }
    guard let block else {
        // It fills the screen by itself, so its neighbor is the whole next page.
        guard let only = onScreen.keys.first else { return nil }
        return .align(block: forward ? only + 1 : only - 1, toTop: forward)
    }
    return .scroll(block: block.key, top: block.value.minY + (forward ? -distance : distance))
}

extension ReaderDocument {
    /** Where a page turn lands past the edge of a chapter: the start of the next or the end of the one before. */
    public func pastChapter(_ chapter: Int, forward: Bool) -> ReaderPosition? {
        if forward {
            return chapter + 1 < chapters.count ? words.position(chapter: chapter + 1, block: -1) : nil
        }
        guard chapter > 0 else { return nil }
        return words.position(chapter: chapter - 1, block: chapters[chapter - 1].blocks.count - 1, offset: .max)
    }
}
