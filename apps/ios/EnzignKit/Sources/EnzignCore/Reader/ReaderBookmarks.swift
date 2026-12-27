import EnzignAPI
import Foundation

public typealias ReaderBookmark = Components.Schemas.EbookBookmark

public let maxReaderBookmarks = 100

extension ReaderBookmark {
    public init(_ at: ReaderPosition) { self.init(chapter: at.chapter, item: at.block + 1, offset: at.offset) }

    public var position: ReaderPosition { ReaderPosition(chapter: chapter, block: item - 1, offset: offset) }
}

extension ReaderPosition {
    /** Whether this comes before `other` in the book. */
    public func isBefore(_ other: ReaderPosition) -> Bool {
        (chapter, block, offset) < (other.chapter, other.block, other.offset)
    }
}

/** The words on screen, from the start of the first line to the end of the last one. */
public struct ReaderSpan: Equatable, Sendable {
    public let top: ReaderPosition
    public let bottom: ReaderPosition

    public init(top: ReaderPosition, bottom: ReaderPosition) {
        self.top = top
        self.bottom = bottom
    }

    public func contains(_ at: ReaderPosition) -> Bool { !at.isBefore(top) && !bottom.isBefore(at) }
}

extension [ReaderBookmark] {
    /** The bookmark button: takes the page's bookmarks away, or adds one at `at` if it has none. */
    public func toggled(on page: ReaderSpan, at: ReaderPosition) -> [ReaderBookmark] {
        let others = filter { !page.contains($0.position) }
        if others.count < count { return others }
        guard count < maxReaderBookmarks else { return self }
        return (self + [ReaderBookmark(at)]).sorted { $0.position.isBefore($1.position) }
    }
}

/** Keeps what was added on either side since `base`, and leaves out what was removed on either. */
public func mergedBookmarks(base: [ReaderBookmark], here: [ReaderBookmark], there: [ReaderBookmark]) -> [ReaderBookmark] {
    let old = Set(base), ours = Set(here), theirs = Set(there)
    var seen = Set<ReaderBookmark>()
    let merged = (there + here).filter { seen.insert($0).inserted && (ours.contains($0) && theirs.contains($0) || !old.contains($0)) }
    return Array(merged.prefix(maxReaderBookmarks))
}
