import Foundation

/**
 * One server's audio on this device, up to a size limit (ADR 0024). Whatever
 * plays is saved in pieces, and the tracks played longest ago go first. The
 * system may delete any file here at any time.
 */
public final class SavedAudio: @unchecked Sendable {
    private let folder: URL
    private let limit: Int64
    private let spare: Int64
    let now: @Sendable () -> Date
    /** Whether tracks come as smaller copies now. */
    let savesData: @Sendable () -> Bool
    private let lock = NSRecursiveLock()
    private var used: Int64?
    /** Apart from [lock], because closing must not wait for files. */
    private let closing = NSLock()
    private var closed = false

    public init(
        folder: URL, limit: Int64 = 2 << 30, spare: Int64 = 1 << 30, now: @escaping @Sendable () -> Date = Date.init,
        savesData: @escaping @Sendable () -> Bool = { false }
    ) {
        self.folder = folder
        self.limit = limit
        self.spare = spare
        self.now = now
        self.savesData = savesData
    }

    /** [path] names the track and the formats or cleaned version asked for. */
    public func track(_ path: String) -> TrackPieces {
        TrackPieces(folder: folder.appendingPathComponent(stableName(path), isDirectory: true), audio: self)
    }

    /**
     * Runs [write], which returns how many bytes it added. Failing only means
     * downloading them again. A full device still lets go of files.
     */
    func change(adds: Bool = true, _ write: () throws -> Int64) {
        lock.withLock {
            guard !closing.withLock({ closed }) else { return }
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                if adds, freeSpace() < spare { return }
                let before = used ?? Self.size(of: folder)
                let total = before + (try write())
                used = total
                if total > limit { trim() }
            } catch {
                used = nil
            }
        }
    }

    /** Whether a file this long leaves room for others. */
    func fits(_ length: Int64) -> Bool { length <= limit / 2 }

    /** After this the folder can be deleted: a player that is still closing won't bring it back. */
    public func close() { closing.withLock { closed = true } }

    /** Makes some room at once, a whole track at a time. */
    private func trim() {
        let tracks = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        let oldestFirst = tracks.map { ($0, TrackPieces.lastPlayed($0)) }.sorted { $0.1 < $1.1 }
        for (track, _) in oldestFirst.dropLast() {
            guard let total = used, total > limit - limit / 10 else { return }
            let size = Self.size(of: track)
            if (try? FileManager.default.removeItem(at: track)) != nil { used = total - size }
        }
    }

    private func freeSpace() -> Int64 {
        let attributes = try? FileManager.default.attributesOfFileSystem(forPath: folder.path)
        return (attributes?[.systemFreeSize] as? NSNumber)?.int64Value ?? .max
    }

    static func size(of folder: URL) -> Int64 {
        guard let files = FileManager.default.enumerator(atPath: folder.path) else { return 0 }
        var total: Int64 = 0
        for case let name as String in files {
            let attributes = try? FileManager.default.attributesOfItem(atPath: folder.appendingPathComponent(name).path)
            guard attributes?[.type] as? FileAttributeType == .typeRegular else { continue }
            total += (attributes?[.size] as? NSNumber)?.int64Value ?? 0
        }
        return total
    }
}
