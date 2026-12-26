import Foundation

/** Where the app keeps downloads, with a folder for each saved server. */
public struct DownloadPlace: Sendable {
    let root: URL

    public init(root: URL) { self.root = root }

    public func folder(_ pairing: UUID) -> URL { root.appendingPathComponent(pairing.uuidString, isDirectory: true) }

    func remove(_ pairing: UUID) { try? FileManager.default.removeItem(at: folder(pairing)) }

    /** An app closed midway can leave a removed server's folder. */
    func sweep(keeping pairings: [UUID]) {
        let kept = Set(pairings.map(\.uuidString))
        for name in (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? [] where !kept.contains(name) {
            try? FileManager.default.removeItem(at: root.appendingPathComponent(name))
        }
    }
}

/**
 * One pairing's downloads on disk: an index, the audio files, and the server's
 * answers (details and covers) that show them without a connection. File names
 * are encoded IDs, so nothing in the folder names a song.
 */
public final class DownloadFolder: @unchecked Sendable {
    private let root: URL
    private let lock = NSLock()
    private var saved: SavedLibrary
    private var revision = 0
    /** False while the index can't be read. Then nothing may be saved or swept, or the audio it names is lost. */
    private let readable: Bool
    /** Space for ordinary writes; nil when the system won't say. */
    let freeSpace: @Sendable () -> Int64?

    private var index: URL { root.appendingPathComponent("index.json") }

    public convenience init(_ root: URL) {
        self.init(root) {
            let values = try? FileManager.default.attributesOfFileSystem(forPath: root.deletingLastPathComponent().path)
            return (values?[.systemFreeSize] as? NSNumber)?.int64Value
        }
    }

    init(_ root: URL, freeSpace: @escaping @Sendable () -> Int64?) {
        self.root = root
        self.freeSpace = freeSpace
        let file = root.appendingPathComponent("index.json")
        let data = try? Data(contentsOf: file)
        readable = data != nil || !FileManager.default.fileExists(atPath: file.path)
        // A damaged index can't come back. The server still has everything it named.
        saved = data.flatMap { try? JSONDecoder().decode(SavedLibrary.self, from: $0) } ?? SavedLibrary()
    }

    public var library: SavedLibrary { lock.withLock { saved } }

    func audio(_ track: String) -> URL { file("audio", track) }
    func unfinished(_ track: String) -> URL { file("audio", track + ".part") }
    /** Which version of the audio an unfinished file is the start of. */
    func version(_ track: String) -> URL { file("audio", track + ".part.tag") }

    /** The downloaded audio for exactly what the player asks for, unless someone cleared the file. */
    public func media(_ path: String) -> (file: URL, track: SavedTrack)? {
        guard let id = Self.trackID(path), let track = library.tracks[id], track.state == .done, track.path == path
        else { return nil }
        let file = audio(id)
        return Self.size(file) == track.bytes ? (file, track) : nil
    }

    /** A failed cleaned recording can be reopened as a separate item from the original download. */
    public func originalForCleanVoice(_ path: String) -> String? {
        guard let id = Self.trackID(path), let track = library.tracks[id],
              MediaFormats.path(track.path, cleanVoice: true) == path else { return nil }
        return media(track.path)?.track.path
    }

    /** The server's saved answer for an API path without its query. */
    func answer(_ path: String) -> Data? { try? Data(contentsOf: file("answers", path)) }

    func hasAnswer(_ path: String) -> Bool { FileManager.default.fileExists(atPath: file("answers", path).path) }

    /** Saves nothing if no download names it any more. */
    func saveAnswer(_ data: Data, for path: String) throws {
        try lock.withLock {
            guard saved.answers.contains(path) else { return }
            let target = file("answers", path)
            try makeFolder(target.deletingLastPathComponent())
            try data.write(to: target, options: .atomic)
        }
    }

    /**
     * Saves the index first and then deletes files it no longer names, so a
     * crash only leaves files behind. On a full device the files go first, to
     * make room for the index. An older [revision] that comes late is ignored.
     */
    func save(_ changed: SavedLibrary, revision number: Int) throws {
        guard readable else { throw CocoaError(.fileReadUnknown) }
        try lock.withLock {
            guard number > revision else { return }
            let body = try JSONEncoder().encode(changed)
            try makeFolder(root)
            do {
                try Self.replace(index, with: body)
            } catch {
                deleteForgotten(changed)
                try Self.replace(index, with: body)
            }
            deleteForgotten(changed)
            saved = changed
            revision = number
        }
    }

    private func deleteForgotten(_ changed: SavedLibrary) {
        for id in Set(saved.tracks.keys).subtracting(changed.tracks.keys) {
            [audio(id), unfinished(id), version(id)].forEach(Self.delete)
        }
        for path in saved.answers.subtracting(changed.answers) { Self.delete(file("answers", path)) }
    }

    /** A rename that outlives a power cut must not name an empty file, so the bytes reach the disk first. */
    private static func replace(_ target: URL, with body: Data) throws {
        let temporary = target.appendingPathExtension("new")
        defer { delete(temporary) }
        try body.write(to: temporary)
        let handle = try FileHandle(forWritingTo: temporary)
        try handle.synchronize()
        try handle.close()
        guard rename(temporary.path, target.path) == 0 else { throw CocoaError(.fileWriteUnknown) }
    }

    /** Deletes files that no download names, such as after an app was closed midway. */
    func sweep() {
        guard readable else { return }
        lock.withLock {
            let audio = saved.tracks.keys.flatMap { [self.audio($0), unfinished($0), version($0)] }
            let wanted = Set((audio + saved.answers.map { file("answers", $0) }).map(\.lastPathComponent))
            for name in ["audio", "answers"] {
                let folder = root.appendingPathComponent(name, isDirectory: true)
                let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
                for file in files where !wanted.contains(file) { Self.delete(folder.appendingPathComponent(file)) }
            }
        }
    }

    func makeFolder(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    }

    private func file(_ folder: String, _ key: String) -> URL {
        let name = key.utf8.map { String($0 >> 4, radix: 16) + String($0 & 15, radix: 16) }.joined()
        return root.appendingPathComponent(folder, isDirectory: true).appendingPathComponent(name)
    }

    static func size(_ file: URL) -> Int64 {
        let values = try? FileManager.default.attributesOfItem(atPath: file.path)
        return (values?[.size] as? NSNumber)?.int64Value ?? 0
    }

    static func delete(_ file: URL) { try? FileManager.default.removeItem(at: file) }

    /** The API path of the detail for a collection such as album/ID. */
    static func detailPath(_ id: String) -> String? {
        let parts = id.split(separator: "/", maxSplits: 1).map(String.init)
        guard parts.count == 2 else { return nil }
        switch SavedKind(rawValue: parts[0]) {
        case .album: return "/library/albums/" + parts[1]
        case .book: return "/library/books/" + parts[1]
        case .playlist: return "/me/playlists/" + parts[1]
        case nil: return nil
        }
    }

    static func coverPath(_ item: CoverItem) -> String { "/library/covers/\(item.kind.rawValue)/\(item.id)" }

    private static func trackID(_ path: String) -> String? {
        let prefix = "/api/v1/media/tracks/"
        guard path.hasPrefix(prefix) else { return nil }
        let id = path.dropFirst(prefix.count).prefix { $0 != "?" }
        return id.isEmpty || id.contains("/") ? nil : String(id).removingPercentEncoding
    }
}
