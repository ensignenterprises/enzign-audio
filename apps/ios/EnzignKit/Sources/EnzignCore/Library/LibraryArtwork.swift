import EnzignAPI
import Foundation
import OpenAPIRuntime

/** An album, book or track whose artwork the server may have. */
public struct CoverItem: Hashable, Sendable {
    public typealias Kind = Operations.GetLibraryCover.Input.Path.KindPayload
    public let kind: Kind
    public let id: String

    public init(_ kind: Kind, _ id: String) {
        self.kind = kind
        self.id = id
    }
}

extension ShelfEntry {
    /** A card for a whole story folder has no artwork of its own. */
    public var cover: CoverItem? {
        if folderCard { return nil }
        if let song, song.albumId == nil { return CoverItem(.track, itemId) }
        return CoverItem(isBook ? .book : .album, page.itemId)
    }
}

extension QueueItem {
    public var cover: CoverItem {
        if let bookId { return CoverItem(.book, bookId) }
        return albumId.map { CoverItem(.album, $0) } ?? CoverItem(.track, id)
    }
}

/** The sizes the server prepares, by their longest edge in pixels. Asking only for these keeps one copy of each. */
public enum CoverSize: Int, CaseIterable, Comparable, Sendable {
    case row = 192
    case shelf = 384
    case player = 768

    /** The smallest that looks sharp. Nobody sees a cover enlarged by a sixth, and the next size is several times the download. */
    public init(pixels: Double) {
        self = Self.allCases.first { Double($0.rawValue) >= pixels * 0.85 } ?? .player
    }

    public static func < (one: Self, other: Self) -> Bool { one.rawValue < other.rawValue }
}

/**
 * The covers of one connected library, kept in memory up to a limit. Two load
 * at a time, a view that goes away stops waiting for its cover, and a cover
 * the server doesn't have is asked for again only after a minute.
 */
@MainActor
public final class LibraryArtwork<Image: Sendable> {
    public struct Decoded: Sendable {
        let image: Image
        let bytes: Int
        /** The longest edge in pixels. */
        let edge: Int

        public init(image: Image, bytes: Int, edge: Int = 0) {
            self.image = image
            self.bytes = bytes
            self.edge = edge
        }
    }

    private struct Key: Hashable {
        let item: CoverItem
        let size: CoverSize
    }

    private struct Kept {
        let cover: Decoded
        var used: Int
    }

    private let client: Client
    private let limit: Int
    private let now: () -> Date
    private let decode: @Sendable (Data) async -> Decoded?
    private let slots = LoadSlots(2)
    private var kept: [Key: Kept] = [:]
    private var bytes = 0
    private var uses = 0
    /** Until when not to ask again, for at most 512 covers. */
    private(set) var missing: [CoverItem: Date] = [:]

    public init(
        client: Client, limit: Int, now: @escaping () -> Date = Date.init,
        decode: @escaping @Sendable (Data) async -> Decoded?
    ) {
        self.client = client
        self.limit = limit
        self.now = now
        self.decode = decode
    }

    /** A cover with at least the detail of [size]. */
    public func cached(_ item: CoverItem, _ size: CoverSize = .player) -> Image? {
        for known in CoverSize.allCases where known >= size {
            let key = Key(item: item, size: known)
            guard let cover = kept[key]?.cover else { continue }
            uses += 1
            kept[key]?.used = uses
            return cover.image
        }
        return nil
    }

    /** Any size, to show until the right one arrives. */
    public func anySize(_ item: CoverItem) -> Image? { cached(item, .row) }

    /** The cover, or nil when there is none, it can't be loaded now or the caller was cancelled. */
    public func load(_ item: CoverItem, _ size: CoverSize = .player) async -> Image? {
        if let image = cached(item, size) { return image }
        guard !isMissing(item), await slots.take() else { return nil }
        defer { slots.give() }
        // Another view may have loaded it while this one waited.
        if let image = cached(item, size) { return image }
        return isMissing(item) ? nil : await fetch(item, size)
    }

    private func isMissing(_ item: CoverItem) -> Bool {
        guard let until = missing[item] else { return false }
        if now() < until { return true }
        missing[item] = nil
        return false
    }

    private func fetch(_ item: CoverItem, _ size: CoverSize) async -> Image? {
        do {
            // The largest is what the server sends without being asked for a size.
            let picture = try await client.getLibraryCover(
                path: .init(kind: item.kind, itemId: item.id), query: .init(size: size == .player ? nil : size.rawValue)
            ).ok.body.jpeg
            guard let cover = try await decode(Data(collecting: picture, upTo: 4 << 20)) else { return nil }
            // A server from before sizes always sends the largest.
            keep(cover, for: Key(item: item, size: max(size, CoverSize(pixels: Double(cover.edge)))))
            return cover.image
        } catch {
            if error.serverStatus == 404 { remember(missing: item) }
            return nil
        }
    }

    private func remember(missing item: CoverItem) {
        if missing.count >= 512 {
            let now = now()
            missing = missing.filter { $0.value > now }
            if missing.count >= 512, let oldest = missing.min(by: { $0.value < $1.value }) { missing[oldest.key] = nil }
        }
        missing[item] = now().addingTimeInterval(60)
    }

    private func keep(_ cover: Decoded, for key: Key) {
        bytes += cover.bytes - (kept[key]?.cover.bytes ?? 0)
        uses += 1
        kept[key] = Kept(cover: cover, used: uses)
        while bytes > limit, let oldest = kept.min(by: { $0.value.used < $1.value.used }) {
            bytes -= oldest.value.cover.bytes
            kept[oldest.key] = nil
        }
    }
}

/** Lets a few loads run at once; the rest wait in order, or leave when cancelled. */
@MainActor
final class LoadSlots {
    private var free: Int
    private var tickets = 0
    private var waiting: [(ticket: Int, resume: CheckedContinuation<Bool, Never>)] = []

    init(_ count: Int) { free = count }

    /** Whether the caller got a slot, which it must give back. False once it is cancelled. */
    func take() async -> Bool {
        if Task.isCancelled { return false }
        if free > 0 {
            free -= 1
            return true
        }
        tickets += 1
        let ticket = tickets
        return await withTaskCancellationHandler {
            await withCheckedContinuation { waiting.append((ticket, $0)) }
        } onCancel: {
            Task { @MainActor in self.leave(ticket) }
        }
    }

    func give() {
        if waiting.isEmpty { free += 1 } else { waiting.removeFirst().resume.resume(returning: true) }
    }

    private func leave(_ ticket: Int) {
        guard let index = waiting.firstIndex(where: { $0.ticket == ticket }) else { return }
        waiting.remove(at: index).resume.resume(returning: false)
    }
}
