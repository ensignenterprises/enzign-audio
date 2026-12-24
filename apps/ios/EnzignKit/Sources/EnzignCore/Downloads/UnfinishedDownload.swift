import Foundation

public enum Fetched: Equatable, Sendable {
    case done(SavedTrack)
    /** The server doesn't have it now. */
    case missing
    /** Nobody answered. */
    case offline
    /** The server answered but can't send this file, such as one it fails to convert. */
    case failed
    /** The answer broke off, because of the network or this file. Progressed if the next try starts further on. */
    case broken(progressed: Bool)
    /** It didn't fit. The next try needs this much room besides the reserve. */
    case noSpace(needed: Int64)
}

/** Gets one audio file for [Downloads], such as with URLSession. */
public protocol AudioFetching: Sendable {
    func fetch(_ download: UnfinishedDownload, received: @escaping @Sendable (Int64) -> Void) async -> Fetched
}

/** What an audio response says before its body. */
public struct AudioAnswer: Sendable {
    let status: Int
    let tag: String
    let type: String
    let contentRange: String
    let length: Int64?

    public init(status: Int, tag: String?, type: String?, contentRange: String?, length: Int64?) {
        self.status = status
        self.tag = tag ?? ""
        self.type = type ?? ""
        self.contentRange = contentRange ?? ""
        self.length = length
    }
}

/**
 * One audio file on its way to the disk. It goes on from an earlier try when
 * that was the same version. Pass it the response as it arrives, in order.
 */
public final class UnfinishedDownload: @unchecked Sendable {
    /** Another download took over the file, as after the connection to the same server was opened again. */
    struct Replaced: Error {}

    /** Leaves room for the system and for this app's other files. */
    static let spareBytes: Int64 = 200 << 20
    private static let checkEvery: Int64 = 16 << 20
    private static let writers = Writers()

    public let track: SavedTrack
    private let folder: DownloadFolder
    private let version: String
    private let ticket: Int
    private var handle: FileHandle?
    private var answer: AudioAnswer?
    private var offset: Int64
    private var checkAt: Int64 = 0
    public private(set) var written: Int64

    init(track: SavedTrack, folder: DownloadFolder) {
        self.track = track
        self.folder = folder
        ticket = Self.writers.take(folder.unfinished(track.id))
        let saved = (try? String(contentsOf: folder.version(track.id), encoding: .utf8)) ?? ""
        offset = saved.isEmpty ? 0 : DownloadFolder.size(folder.unfinished(track.id))
        version = offset > 0 ? saved : ""
        written = offset
    }

    /** Asks for the rest, or for the whole file if it has changed. */
    public var headers: [String: String] {
        version.isEmpty ? [:] : ["Range": "bytes=\(offset)-", "If-Range": version]
    }

    /** Nil to receive the body; otherwise the outcome, and the body isn't needed. */
    public func begin(_ answer: AudioAnswer) -> Fetched? {
        switch answer.status {
        case 200: offset = 0
        case 206 where answer.contentRange.hasPrefix("bytes \(offset)-"): break
        case 206, 416:
            // The unfinished file is not a start of what the server has.
            discard()
            return .broken(progressed: false)
        case 404, 410: return .missing
        // The tunnel reports a server that it can't reach this way.
        case 502, 504: return .offline
        default: return .failed
        }
        self.answer = answer
        // The old start of a file that has to begin again only takes up room.
        if offset == 0 {
            discard()
            written = 0
        }
        guard hasRoom(for: answer.length ?? 0) else { return .noSpace(needed: stillNeeded) }
        do {
            let part = folder.unfinished(track.id)
            if offset == 0 {
                try folder.makeFolder(part.deletingLastPathComponent())
                // The version goes first: without it an unfinished file starts over.
                try Data(answer.tag.utf8).write(to: folder.version(track.id))
                guard FileManager.default.createFile(atPath: part.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
            }
            let handle = try FileHandle(forWritingTo: part)
            try handle.truncate(atOffset: UInt64(offset))
            self.handle = handle
            written = offset
            checkAt = written + Self.checkEvery
            return nil
        } catch {
            return interrupted()
        }
    }

    /** Throws when the download has to stop; [interrupted] then says why. */
    public func append(_ data: Data) throws {
        guard Self.writers.holds(ticket, folder.unfinished(track.id)) else { throw Replaced() }
        try handle?.write(contentsOf: data)
        written += Int64(data.count)
        // A conversion doesn't say how long it is.
        if written >= checkAt {
            guard hasRoom(for: 0) else { throw CocoaError(.fileWriteOutOfSpace) }
            checkAt = written + Self.checkEvery
        }
    }

    /** The response ended without an error. */
    public func finish() -> Fetched {
        // A converted song has no length; the server breaks the connection if it can't finish one.
        guard let answer, written > 0, answer.length.map({ written == offset + $0 }) ?? true,
              Self.writers.holds(ticket, folder.unfinished(track.id))
        else { return interrupted() }
        do {
            // On the disk before the index says that it is complete.
            try handle?.synchronize()
            stop()
            let target = folder.audio(track.id)
            DownloadFolder.delete(target)
            try FileManager.default.moveItem(at: folder.unfinished(track.id), to: target)
        } catch {
            return interrupted()
        }
        DownloadFolder.delete(folder.version(track.id))
        var done = track
        done.state = .done
        done.bytes = written
        done.type = answer.type
        done.tag = answer.tag
        return .done(done)
    }

    /** The connection broke, or a write failed. */
    public func interrupted() -> Fetched {
        stop()
        guard let answer else { return .offline }
        guard Self.writers.holds(ticket, folder.unfinished(track.id)) else { return .broken(progressed: false) }
        let resumable = !answer.tag.isEmpty
        let full = !hasRoom(for: 0)
        // Without a version it can't be continued.
        if !resumable { discard() }
        return full ? .noSpace(needed: stillNeeded) : .broken(progressed: resumable && written > offset)
    }

    private var stillNeeded: Int64 {
        let arrived = written - offset
        // It says nothing about its length, but it is longer than this.
        guard let answer, let length = answer.length else { return arrived + Self.checkEvery }
        // Without a version it starts over.
        return answer.tag.isEmpty ? length : length - arrived
    }

    private func hasRoom(for bytes: Int64) -> Bool {
        folder.freeSpace().map { $0 >= bytes + Self.spareBytes } ?? true
    }

    private func stop() {
        try? handle?.close()
        handle = nil
    }

    private func discard() {
        DownloadFolder.delete(folder.unfinished(track.id))
        DownloadFolder.delete(folder.version(track.id))
    }

    /** Only the newest download of a file may write it. */
    private final class Writers: @unchecked Sendable {
        private let lock = NSLock()
        private var newest: [String: Int] = [:]
        private var last = 0

        func take(_ file: URL) -> Int {
            lock.withLock {
                last += 1
                newest[file.path] = last
                return last
            }
        }

        func holds(_ ticket: Int, _ file: URL) -> Bool { lock.withLock { newest[file.path] == ticket } }
    }
}
