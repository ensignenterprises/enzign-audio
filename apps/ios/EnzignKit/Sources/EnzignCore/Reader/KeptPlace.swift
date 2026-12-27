import EnzignAPI
import Foundation

/** A place in a shared book that the server hasn't confirmed. */
public struct KeptPlace: Codable, Equatable, Sendable {
    /** What the server last confirmed. The reader went on from here. */
    public let base: SharedReading
    public let place: SharedReading
    /** Fingerprints of what was sent since. The server may have taken any one. */
    var sent: [String] = []
    /** Bookmarks removed since. One may have reached the server and come back with another device's save. */
    var gone: [ReaderBookmark]?
    /** Bookmarks added since, also those that `base` had and that were removed in between. */
    var added: [ReaderBookmark]?

    func isOwn(_ stored: SharedReading) -> Bool {
        stored.isSamePlace(as: base) || sent.contains(stored.fingerprint)
    }

    /**
     * The place to go on from when the server has [stored]. If that came from
     * another device, only what changed on one side is taken from that side.
     */
    func resolve(_ stored: SharedReading) -> SharedReading {
        if stored.revision == base.revision || isOwn(stored) {
            var own = place.with(revision: stored.revision)
            // Without bookmarks, one side is from before they existed, and the server's answer holds.
            own.bookmarks = stored.bookmarks.map { place.bookmarks ?? $0 }
            return own
        }
        var result: SharedReading
        if stored.spot == base.spot {
            result = place
        } else if place.spot == base.spot {
            result = stored
        } else {
            result = place.spot > stored.spot ? place : stored
        }
        result.marks = mergedMarks(base: base.marks, here: place.marks, there: stored.marks)
        result.bookmarks = merged(stored).map { Array($0.prefix(maxReaderBookmarks)) }
        return result.with(revision: stored.revision)
    }

    /** What didn't fit when `resolve` took in the bookmarks of another device. */
    func overflow(_ stored: SharedReading) -> [ReaderBookmark] {
        if stored.revision == base.revision || isOwn(stored) { return [] }
        return Array((merged(stored) ?? []).dropFirst(maxReaderBookmarks))
    }

    private func merged(_ stored: SharedReading) -> [ReaderBookmark]? {
        guard let there = stored.bookmarks else { return nil }
        guard let here = place.bookmarks else { return there }
        let new = Set(added ?? [])
        let old = ((base.bookmarks ?? []) + (gone ?? [])).filter { !new.contains($0) }
        return mergedBookmarks(base: old, here: here, there: there)
    }
}

extension SharedReading {
    /** Compares furthest in the book first. */
    fileprivate var spot: Spot { Spot(percent: percent, chapter: chapter, item: item, offset: offset) }

    func isSamePlace(as other: SharedReading) -> Bool {
        var place = with(revision: other.revision)
        place.bookmarks = other.bookmarks
        return place == other && (bookmarks ?? []) == (other.bookmarks ?? [])
    }

    func with(revision: Int) -> SharedReading {
        var place = self
        place.revision = revision
        return place
    }

    /** FNV-1a over everything but the revision. It only tells this device's own saves apart. */
    var fingerprint: String {
        let marks = marks.map { "\($0.chapter),\($0.item),\($0.note)" }
        // No bookmarks read the same as from a server or an app that has none.
        let bookmarks = (bookmarks ?? []).map { "b\($0.chapter),\($0.item),\($0.offset)" }
        let text = (["\(chapter),\(item),\(offset),\(percent)"] + marks + bookmarks).joined(separator: "\u{1f}")
        let hash = text.utf8.reduce(UInt64(0xcbf2_9ce4_8422_2325)) { ($0 ^ UInt64($1)) &* 0x100_0000_01b3 }
        return String(hash, radix: 16)
    }
}

private struct Spot: Comparable {
    let percent, chapter, item, offset: Int

    static func < (left: Spot, right: Spot) -> Bool {
        (left.percent, left.chapter, left.item, left.offset) < (right.percent, right.chapter, right.item, right.offset)
    }
}

private func mergedMarks(base: [ReaderMark], here: [ReaderMark], there: [ReaderMark]) -> [ReaderMark] {
    let key = { (mark: ReaderMark) in [mark.chapter, mark.item] }
    let index = { (marks: [ReaderMark]) in Dictionary(marks.map { (key($0), $0) }, uniquingKeysWith: { first, _ in first }) }
    let old = index(base), ours = index(here), theirs = index(there)
    var seen = Set<[Int]>()
    let merged = (there + here).map(key).filter { seen.insert($0).inserted }.compactMap { key -> ReaderMark? in
        let mine = ours[key], other = theirs[key]
        if mine == old[key] { return other }
        if other == old[key] || mine == other { return mine }
        guard var mark = mine, let other else { return mine ?? other }
        // Both devices edited the note, so both texts stay, as far as they fit.
        let joined = [mark.note, other.note].filter { !$0.isEmpty }.joined(separator: "\n")
        mark.note = String(String.UnicodeScalarView(joined.unicodeScalars.prefix(512)))
        return mark
    }
    return Array(merged.prefix(100))
}
