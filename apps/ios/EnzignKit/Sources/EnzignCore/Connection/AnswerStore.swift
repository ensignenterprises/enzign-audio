import Foundation

/** An answer on this device. The tag is empty if the server can't tell whether it changed. */
struct SavedAnswer: Codable, Equatable {
    let path: String
    let tag: String
    let type: String
    /** When it was last known to be current, and for how many seconds that lasts. */
    var checkedAt: Date
    let fresh: TimeInterval
    let body: Data

    // A clock that was set back must not keep an answer for longer.
    func isFresh(_ now: Date) -> Bool { now >= checkedAt && now < checkedAt.addingTimeInterval(fresh) }
}

/** One server's saved answers, up to a size limit. File names are hashes. */
final class AnswerStore: @unchecked Sendable {
    private let folder: URL
    private let limit: Int64
    private let lock = NSLock()
    private var used: Int64?
    private var closed = false

    init(folder: URL, limit: Int64 = 64 << 20) {
        self.folder = folder
        self.limit = limit
    }

    func read(_ path: String) -> SavedAnswer? {
        let file = file(path)
        guard let data = try? Data(contentsOf: file),
              let answer = try? PropertyListDecoder().decode(SavedAnswer.self, from: data), answer.path == path
        else { return nil }
        // The ones shown longest ago go first when the folder is full.
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
        return answer
    }

    /** Failing, as on a full disk, only means downloading it again. */
    func store(_ answer: SavedAnswer) {
        let encoder = PropertyListEncoder()
        encoder.outputFormat = .binary
        guard let data = try? encoder.encode(answer) else { return }
        lock.withLock {
            guard !closed else { return }
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                let before = used ?? files().reduce(0) { $0 + $1.size }
                let file = file(answer.path)
                let replaced = Self.size(file)
                try data.write(to: file, options: .atomic)
                used = before + Int64(data.count) - replaced
                if let used, used > limit { trim() }
            } catch {
                used = nil
            }
        }
    }

    func delete(_ path: String) {
        lock.withLock {
            let file = file(path)
            let size = Self.size(file)
            if (try? FileManager.default.removeItem(at: file)) != nil { used = used.map { $0 - size } }
        }
    }

    /** After this the folder can be deleted: a late answer won't bring it back. */
    func close() { lock.withLock { closed = true } }

    private func trim() {
        for file in files().sorted(by: { $0.shown < $1.shown }) {
            guard let total = used, total > limit - limit / 10 else { return }
            if (try? FileManager.default.removeItem(at: file.url)) != nil { used = total - file.size }
        }
    }

    private func files() -> [(url: URL, size: Int64, shown: Date)] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        return names.compactMap { name in
            let url = folder.appendingPathComponent(name)
            guard let attributes = try? FileManager.default.attributesOfItem(atPath: url.path) else { return nil }
            return (url, (attributes[.size] as? NSNumber)?.int64Value ?? 0, attributes[.modificationDate] as? Date ?? .distantPast)
        }
    }

    private static func size(_ file: URL) -> Int64 {
        let attributes = try? FileManager.default.attributesOfItem(atPath: file.path)
        return (attributes?[.size] as? NSNumber)?.int64Value ?? 0
    }

    private func file(_ path: String) -> URL { folder.appendingPathComponent(stableName(path)) }
}
