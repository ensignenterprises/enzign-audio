import Foundation

public enum SavedKind: String, Codable, Sendable { case album, book, playlist }

/** Missing is a track the server no longer has; the rest of its collection still plays. */
public enum SavedState: String, Codable, Sendable { case waiting, done, missing }

/** An album, story or playlist kept on this device, with its track IDs in order. */
public struct SavedCollection: Codable, Equatable, Sendable, Identifiable {
    public let kind: SavedKind
    public let itemId: String
    public let title: String
    public let artist: String?
    public let tracks: [String]
    /** The API paths of the covers that show it. */
    let covers: [String]

    init(kind: SavedKind, itemId: String, title: String, artist: String?, tracks: [String], covers: [String] = []) {
        self.kind = kind
        self.itemId = itemId
        self.title = title
        self.artist = artist
        self.tracks = tracks
        self.covers = covers
    }

    /** Names it the way shelves do, such as album/ID. */
    public var id: String { Self.id(kind, itemId) }

    public static func id(_ kind: SavedKind, _ itemId: String) -> String { kind.rawValue + "/" + itemId }
}

/** One audio file. [path] is what this device's player asks the server for. */
public struct SavedTrack: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let path: String
    public var state: SavedState = .waiting
    public var bytes: Int64 = 0
    public var type = ""
    public var tag = ""

    public init(id: String, title: String, path: String) {
        self.id = id
        self.title = title
        self.path = path
    }
}

/** Everything one pairing keeps for listening without a connection. */
public struct SavedLibrary: Codable, Equatable, Sendable {
    public var collections: [SavedCollection] = []
    public var tracks: [String: SavedTrack] = [:]
    public var mobileData = false

    public init() {}

    public var bytes: Int64 { tracks.values.reduce(0) { $0 + $1.bytes } }

    /** The server's answers that these collections need without a connection. */
    var answers: Set<String> {
        Set(collections.flatMap { $0.covers + [DownloadFolder.detailPath($0.id)].compactMap { $0 } })
    }

    public func collection(_ id: String) -> SavedCollection? { collections.first { $0.id == id } }

    func nextWaiting(skipping skipped: Set<String>) -> SavedTrack? {
        for collection in collections {
            for id in collection.tracks where !skipped.contains(id) {
                if let track = tracks[id], track.state == .waiting { return track }
            }
        }
        return nil
    }

    /** Adds [collection] or replaces an older version of it, keeping files that are still wanted. */
    mutating func keep(_ collection: SavedCollection, wanted: [SavedTrack]) {
        if let index = collections.firstIndex(where: { $0.id == collection.id }) {
            collections[index] = collection
        } else {
            collections.append(collection)
        }
        for track in wanted {
            // The server lists a missing track again, as after its drive came back, so it is worth another try.
            if let known = tracks[track.id], known.path == track.path, known.state != .missing { continue }
            tracks[track.id] = track
        }
        prune()
    }

    mutating func remove(_ id: String) {
        collections.removeAll { $0.id == id }
        prune()
    }

    /** Records what happened to a track, unless it was removed meanwhile. */
    mutating func update(_ track: SavedTrack) {
        if tracks[track.id] != nil { tracks[track.id] = track }
    }

    private mutating func prune() {
        let wanted = Set(collections.flatMap(\.tracks))
        tracks = tracks.filter { wanted.contains($0.key) }
    }

    public func progress(_ id: String) -> DownloadProgress? {
        guard let saved = collection(id)?.tracks.compactMap({ tracks[$0] }) else { return nil }
        return DownloadProgress(
            done: saved.filter { $0.state == .done }.count, total: saved.count,
            missing: saved.filter { $0.state == .missing }.count, bytes: saved.reduce(0) { $0 + $1.bytes }
        )
    }
}

/** How far one collection is. */
public struct DownloadProgress: Equatable, Sendable {
    public let done: Int
    public let total: Int
    public let missing: Int
    public let bytes: Int64

    public var finished: Bool { done + missing == total }

    public var label: String {
        if !finished { return "\(done) of \(total) downloaded" }
        return missing > 0 ? "\(done) of \(total) downloaded; the server no longer has the rest" : "Downloaded"
    }
}
