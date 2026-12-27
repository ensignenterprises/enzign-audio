import Foundation

/**
 Looking at another part of the book without losing the place. After a jump the saved place stays at `home` until the
 reader has read on for a few pages, goes back, or chooses to stay.
 */
public struct ReaderLookAround: Equatable, Sendable {
    /** Where one tap leads back to. */
    public private(set) var home: ReaderPosition?
    /** Whether the saved place is still `home`. A voice takes the saved place along when it jumps. */
    public private(set) var holds = false
    private var landed = 0
    private var since = Date.distantPast

    public init() {}

    public mutating func jump(from: ReaderPosition, toWord word: Int, speaking: Bool, now: Date = Date()) {
        // After a voice jumped along and stopped there, its place is the saved one.
        if home == nil || !holds && !speaking { home = from }
        holds = !speaking
        landed = word
        since = now
    }

    /** Reports the word now at the top of the screen, which ends this once it counts as reading. */
    public mutating func moved(toWord word: Int, pageWords: Int, now: Date = Date()) {
        guard home != nil else { return }
        landed = min(landed, word)
        // A page button leaves a line in view and paragraphs differ, so a page is a little less than one.
        let pages = Double(word - landed) / Double(max(1, pageWords)), seconds = now.timeIntervalSince(since)
        if (pages >= 2.5 && seconds >= 15) || (pages >= 0.7 && seconds >= 60) { clear() }
    }

    public mutating func clear() { self = ReaderLookAround() }
}
