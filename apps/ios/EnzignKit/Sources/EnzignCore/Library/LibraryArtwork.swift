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
    public var cover: CoverItem? { folderCard ? nil : CoverItem(isBook ? .book : .album, itemId) }
}

extension QueueItem {
    public var cover: CoverItem {
        if let bookId { return CoverItem(.book, bookId) }
        return albumId.map { CoverItem(.album, $0) } ?? CoverItem(.track, id)
    }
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

        public init(image: Image, bytes: Int) {
            self.image = image
            self.bytes = bytes
        }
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
    private var kept: [CoverItem: Kept] = [:]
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

    public func cached(_ item: CoverItem) -> Image? {
        guard let cover = kept[item]?.cover else { return nil }
        uses += 1
        kept[item]?.used = uses
        return cover.image
    }

    /** The cover, or nil when there is none, it can't be loaded now or the caller was cancelled. */
    public func load(_ item: CoverItem) async -> Image? {
        if let image = cached(item) { return image }
        guard !isMissing(item), await slots.take() else { return nil }
        defer { slots.give() }
        // Another view may have loaded it while this one waited.
        if let image = cached(item) { return image }
        return isMissing(item) ? nil : await fetch(item)
    }

    private func isMissing(_ item: CoverItem) -> Bool {
        guard let until = missing[item] else { return false }
        if now() < until { return true }
        missing[item] = nil
        return false
    }

    private func fetch(_ item: CoverItem) async -> Image? {
        do {
            switch try await client.getLibraryCover(path: .init(kind: item.kind, itemId: item.id)) {
            case let .ok(response):
                let data = try await Data(collecting: response.body.jpeg, upTo: 4 << 20)
                guard let cover = await decode(data) else { return nil }
                keep(cover, for: item)
                return cover.image
            case .notFound:
                remember(missing: item)
                return nil
            default:
                return nil
            }
        } catch {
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

    private func keep(_ cover: Decoded, for item: CoverItem) {
        bytes += cover.bytes - (kept[item]?.cover.bytes ?? 0)
        uses += 1
        kept[item] = Kept(cover: cover, used: uses)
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
