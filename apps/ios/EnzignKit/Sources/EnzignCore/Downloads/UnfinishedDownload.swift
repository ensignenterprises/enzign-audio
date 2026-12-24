import Foundation

public enum Fetched: Equatable, Sendable {
    case done(SavedTrack)
    /** The server doesn't have it any more. */
    case missing
    /** The server can't be reached, or is busy. */
    case tryAgain
    /** The server refuses this file for now, as after an edit that it hasn't scanned. */
    case refused
    case noSpace
}

/** Gets one audio file for [Downloads], such as with URLSession. */
public protocol AudioFetching: Sendable {
    func fetch(_ download: UnfinishedDownload, received: @escaping @Sendable (Int64) -> Void) async -> Fetched
}

/**
 * One audio file on its way to the disk. It goes on from an earlier try when
 * that was the same version. Pass it the response as it arrives, in order.
 */
public final class UnfinishedDownload: @unchecked Sendable {
    /** Leaves room for the system and for this app's other files. */
    static let spareBytes: Int64 = 200 << 20

    public let track: SavedTrack
    private let folder: DownloadFolder
    private let version: String
    private var handle: FileHandle?
    private var expected: Int64?
    private var tag = ""
    private var type = ""
    public private(set) var written: Int64 = 0

    init(track: SavedTrack, folder: DownloadFolder) {
        self.track = track
        self.folder = folder
        let saved = (try? String(contentsOf: folder.version(track.id), encoding: .utf8)) ?? ""
        written = saved.isEmpty ? 0 : DownloadFolder.size(folder.unfinished(track.id))
        version = written > 0 ? saved : ""
    }

    /** Asks for the rest, or for the whole file if it has changed. */
    public var headers: [String: String] {
        version.isEmpty ? [:] : ["Range": "bytes=\(written)-", "If-Range": version]
    }

    /** Nil to receive the body; otherwise the outcome, and the body isn't needed. */
    public func begin(status: Int, tag: String?, type: String?, length: Int64?) -> Fetched? {
        switch status {
        case 200, 206: break
        case 404, 410: return .missing
        case 416:
            // The unfinished file is not a start of the current one.
            discard()
            return .tryAgain
        case 500...599: return .tryAgain
        default: return .refused
        }
        if let free = folder.freeSpace, free < (length ?? 0) + Self.spareBytes { return .noSpace }
        self.tag = tag ?? ""
        self.type = type ?? ""
        do {
            let part = folder.unfinished(track.id)
            if status == 200 {
                written = 0
                try folder.makeFolder(part.deletingLastPathComponent())
                // The tag goes first: without it an unfinished file starts over.
                DownloadFolder.delete(part)
                try Data(self.tag.utf8).write(to: folder.version(track.id))
                guard FileManager.default.createFile(atPath: part.path, contents: nil) else { return .noSpace }
            }
            expected = length.map { written + $0 }
            let handle = try FileHandle(forWritingTo: part)
            try handle.seekToEnd()
            self.handle = handle
            return nil
        } catch {
            return .tryAgain
        }
    }

    public func append(_ data: Data) throws {
        try handle?.write(contentsOf: data)
        written += Int64(data.count)
    }

    /** The response ended without an error. */
    public func finish() -> Fetched {
        stop()
        // A converted song has no length; the server breaks the connection if it can't finish one.
        if let expected, written != expected { return .tryAgain }
        if written == 0 { return .refused }
        do {
            let target = folder.audio(track.id)
            DownloadFolder.delete(target)
            try FileManager.default.moveItem(at: folder.unfinished(track.id), to: target)
        } catch {
            return .tryAgain
        }
        DownloadFolder.delete(folder.version(track.id))
        var done = track
        done.state = .done
        done.bytes = written
        done.type = type
        done.tag = tag
        return .done(done)
    }

    /** The connection broke, or a write failed. */
    public func interrupted() -> Fetched {
        stop()
        if let free = folder.freeSpace, free < Self.spareBytes { return .noSpace }
        return .tryAgain
    }

    private func stop() {
        try? handle?.close()
        handle = nil
    }

    private func discard() {
        DownloadFolder.delete(folder.unfinished(track.id))
        DownloadFolder.delete(folder.version(track.id))
    }
}
