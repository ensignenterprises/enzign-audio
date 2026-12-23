import EnzignAPI
import Foundation

public typealias LibraryTrack = Components.Schemas.LibraryTrack

/** One file in the queue, with what the lock screen and player show for it. */
public struct QueueItem: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let artist: String?
    public let artistId: String?
    public let albumId: String?
    public let collection: String?
    public let mediaPath: String
    public let durationMs: Int64
    public let gainDb: Double?
    /** Set for a book's parts, so positions save per book. */
    public let bookId: String?
    public let chapters: [Chapter]
    var storyResume: StoryResume?

    public struct Chapter: Codable, Equatable, Sendable {
        public let title: String
        public let startMs: Int64
    }

    public init(track: LibraryTrack, artist: String?, collection: String?, bookId: String? = nil, albumId: String? = nil) {
        id = track.id
        title = track.title
        self.artist = bookId == nil ? track.artist ?? artist : artist ?? track.artist
        artistId = track.artistId
        self.albumId = albumId ?? track.albumId
        self.collection = collection ?? track.collection
        mediaPath = track.mediaUrl
        durationMs = Int64(track.durationMs)
        gainDb = track.gainDb.flatMap { $0.isFinite ? $0 : nil }
        self.bookId = bookId
        // One item per file keeps resume points file-relative; chapters are cues within it.
        var seen = Set<Int64>()
        chapters = bookId == nil ? [] : track.chapters
            .sorted { $0.startMs < $1.startMs }
            .compactMap { chapter in
                let start = Int64(chapter.startMs)
                guard seen.insert(start).inserted else { return nil }
                return Chapter(title: chapter.title, startMs: start)
            }
    }

    public var playbackVolume: Float {
        guard bookId == nil, let gainDb, gainDb.isFinite else { return 1 }
        return Float(pow(10, min(0, max(-24, gainDb)) / 20))
    }
}

/** A place to jump to in the queue: a file, or a chapter within a book's file. */
public struct PlaybackCue: Equatable, Sendable {
    public let itemIndex: Int
    public let title: String
    public let positionMs: Int64

    public init(itemIndex: Int, title: String, positionMs: Int64) {
        self.itemIndex = itemIndex
        self.title = title
        self.positionMs = positionMs
    }
}

/**
 * The play order: the items as given and, when shuffled, a permutation that
 * starts at the item the listener chose. The queue owns order only; the
 * engine owns time.
 */
public struct PlaybackQueue: Codable, Equatable, Sendable {
    public private(set) var items: [QueueItem]
    /** Index into [items] of the item playing. */
    public private(set) var current: Int
    public private(set) var shuffled: Bool
    private var order: [Int]
    // An end-of-chapter timer may preload the next story. Until it starts,
    // neither pausing nor leaving the player should write that story's progress.
    private var heldForSleep = false
    public var progressBookId: String? { heldForSleep ? nil : item.bookId }
    public mutating func beginPlayback() { heldForSleep = false }

    public init(items: [QueueItem], start: Int, shuffle: Bool = false, seed: UInt64 = .random(in: .min ... .max)) {
        precondition(items.indices.contains(start))
        self.items = items
        current = start
        shuffled = shuffle
        order = Array(items.indices)
        if shuffle { order = Self.shuffledOrder(count: items.count, first: start, seed: seed) }
    }

    private enum CodingKeys: String, CodingKey { case items, current, shuffled, order, heldForSleep }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        items = try values.decode([QueueItem].self, forKey: .items)
        current = try values.decode(Int.self, forKey: .current)
        shuffled = try values.decode(Bool.self, forKey: .shuffled)
        order = try values.decode([Int].self, forKey: .order)
        heldForSleep = try values.decodeIfPresent(Bool.self, forKey: .heldForSleep) ?? false
        guard items.indices.contains(current), order.count == items.count, Set(order) == Set(items.indices),
              items.enumerated().allSatisfy({ index, item in
                  guard let resume = item.storyResume else { return true }
                  let (part, overflow) = index.addingReportingOverflow(resume.partOffset)
                  return !overflow && items.indices.contains(part) && item.bookId == items[part].bookId
              }) else {
            throw DecodingError.dataCorruptedError(forKey: .order, in: values, debugDescription: "Invalid local queue")
        }
    }

    public var item: QueueItem { items[current] }
    public var isBook: Bool { item.bookId != nil }
    private var position: Int { order.firstIndex(of: current) ?? 0 }
    public var hasNext: Bool { position + 1 < order.count }
    public var hasPrevious: Bool { position > 0 }
    public var upcomingDurationMs: Double {
        var previous = item.bookId
        var total = 0.0
        for index in order.dropFirst(position + 1) {
            let next = items[index]
            if next.bookId != previous, let resume = next.storyResume {
                if resume.partOffset > 0 { continue }
                total += Double(max(0, next.durationMs - resume.positionMs))
            } else {
                total += Double(max(0, next.durationMs))
            }
            previous = next.bookId
        }
        return total
    }

    /** Moves to the next item in play order, or returns false at the end. */
    public mutating func advance() -> Bool {
        guard hasNext else { return false }
        current = order[position + 1]
        return true
    }

    public mutating func back() -> Bool {
        guard hasPrevious else { return false }
        current = order[position - 1]
        return true
    }

    public mutating func jump(to index: Int) {
        precondition(items.indices.contains(index))
        current = index
    }

    public mutating func setShuffle(_ on: Bool, seed: UInt64 = .random(in: .min ... .max)) {
        guard !isBook, on != shuffled else { return }
        shuffled = on
        order = on ? Self.shuffledOrder(count: items.count, first: current, seed: seed) : Array(items.indices)
    }

    /** Every cue in play order: one per item, plus one per chapter in a book's parts. */
    public var cues: [PlaybackCue] {
        order.flatMap { index -> [PlaybackCue] in
            let item = items[index]
            var cues: [PlaybackCue] = []
            if item.chapters.first?.startMs != 0 { cues.append(PlaybackCue(itemIndex: index, title: item.title, positionMs: 0)) }
            cues += item.chapters.map { chapter in
                PlaybackCue(itemIndex: index, title: chapter.title.isEmpty ? item.title : chapter.title, positionMs: chapter.startMs)
            }
            return cues
        }
    }

    /** The cue playing at [positionMs] in the current item. */
    public func currentCue(in cues: [PlaybackCue], positionMs: Int64) -> Int? {
        cues.lastIndex { $0.itemIndex == current && $0.positionMs <= positionMs }
    }

    /** A deterministic Fisher-Yates permutation that starts at [first]. */
    static func shuffledOrder(count: Int, first: Int, seed: UInt64) -> [Int] {
        var generator = SplitMix64(seed: seed)
        var rest = Array(0..<count).filter { $0 != first }
        if rest.count > 1 {
            for index in stride(from: rest.count - 1, to: 0, by: -1) {
                let other = Int(generator.next() % UInt64(index + 1))
                rest.swapAt(index, other)
            }
        }
        return [first] + rest
    }
}

/** A small seeded generator, so shuffles are reproducible in tests. */
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) { state = seed }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

/**
 * The container:codec pairs AVFoundation plays, for the media API's
 * formats parameter. The server sends the original when it matches one and
 * otherwise transcodes to fragmented MP4 with AAC (mp4:aac). MP3 in MP4 is
 * left out: AVPlayer reports it as finished at once.
 */
public enum MediaFormats {
    public static let playable = [
        "mp3:mp3", "mp4:aac", "mp4:alac", "mov:aac", "mov:alac", "aac:aac", "flac:flac",
        "wav:pcm_s16le", "wav:pcm_s24le", "wav:pcm_f32le", "aiff:pcm_s16be", "aiff:pcm_s24be",
        "caf:aac", "caf:alac", "caf:pcm_s16le", "caf:opus",
    ].joined(separator: ",")

    /**
     * [mediaPath] with the formats this device plays, or only the server's
     * conversion. [cleanVoice] asks for the cleaned version of a story.
     */
    public static func path(_ mediaPath: String, converted: Bool = false, cleanVoice: Bool = false) -> String {
        guard var parts = URLComponents(string: mediaPath) else { return mediaPath }
        var query = parts.queryItems ?? []
        query.removeAll { $0.name == "formats" || $0.name == "voice" }
        query.append(URLQueryItem(name: "formats", value: converted ? "mp4:aac" : playable))
        if cleanVoice { query.append(URLQueryItem(name: "voice", value: "clean")) }
        parts.queryItems = query
        // Commas and colons are safe in a query; keep the path readable in logs.
        return parts.string ?? mediaPath
    }
}

public typealias QueueRepeat = Components.Schemas.QueueSnapshot.RepeatModePayload

extension PlaybackQueue {
    /** A manual skip ignores repeat-one. Repeat-all wraps in the displayed order. */
    public mutating func advance(repeating mode: QueueRepeat, automatic: Bool, sleeping: Bool = false) -> Bool {
        if !(automatic && mode == .one), !advance() {
            guard mode == .all else { return false }
            current = order[0]
        }
        heldForSleep = sleeping
        return true
    }

    /** Commit manual edits in the displayed order, retaining duplicate occurrences by index. */
    private mutating func commitOrder() {
        let active = position
        items = order.map { items[$0] }
        order = Array(items.indices)
        current = active
        shuffled = false
    }

    public mutating func move(from source: Int, to destination: Int) {
        guard !isBook, order.indices.contains(source), order.indices.contains(destination), source != destination else { return }
        let index = order.remove(at: source)
        order.insert(index, at: destination)
        commitOrder()
    }

    public mutating func remove(at index: Int) {
        guard !isBook, order.indices.contains(index), order[index] != current else { return }
        order.remove(at: index)
        commitOrder()
    }

    /** The queue without a track, or nil if it held nothing else. It goes on with the track after it. */
    public func without(_ track: String) -> PlaybackQueue? {
        var queue = self
        while let place = queue.order.firstIndex(where: { queue.items[$0].id == track }) {
            if queue.order[place] == queue.current, !queue.advance(), !queue.back() { return nil }
            queue.order.remove(at: place)
            queue.commitOrder()
        }
        return queue
    }

    public mutating func enqueue(_ track: LibraryTrack, next: Bool) {
        guard !isBook else { return }
        let insertion = next ? position + 1 : order.count
        order.insert(items.count, at: insertion)
        items.append(QueueItem(track: track, artist: nil, collection: nil))
        commitOrder()
    }

    public func nextChapter(after milliseconds: Int64) -> Int64? {
        item.chapters.first { $0.startMs > milliseconds }?.startMs
    }

    public func snapshot(at milliseconds: Int64, rate: Float, repeating mode: QueueRepeat) -> Components.Schemas.QueueSnapshot? {
        guard items.count <= 500, milliseconds >= 0, (0.25...4).contains(rate) else { return nil }
        let book = item.bookId
        return .init(
            trackIds: order.map { items[$0].id }, index: position, positionMs: milliseconds,
            playbackRate: rate, repeatMode: mode, bookId: items.allSatisfy { $0.bookId == book } ? book : nil,
            mode: isBook ? .spoken : .standard
        )
    }

    public init?(saved: Components.Schemas.PlaybackQueue) {
        let state = saved.snapshot
        let spoken = state.mode.map { $0 == .spoken } ?? (state.bookId != nil)
        guard saved.tracks.indices.contains(state.index), saved.tracks.count <= 500,
              saved.tracks.map(\.id) == state.trackIds, state.positionMs >= 0,
              (0.25...4).contains(state.playbackRate),
              saved.tracks.allSatisfy({ track in
                  (!spoken || track.bookId != nil) && (state.bookId == nil || state.bookId == track.bookId)
              }) else { return nil }
        self.init(items: saved.tracks.map {
            QueueItem(track: $0, artist: nil, collection: nil, bookId: spoken ? $0.bookId : nil)
        }, start: state.index)
    }
}
