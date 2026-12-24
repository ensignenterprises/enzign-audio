import Foundation

/** When this app last changed a server's library. It is a file, so that it also counts after a restart. */
struct ChangeMark: Sendable {
    let file: URL

    /** Failing means that lists show once more as they were, and then as they are. */
    func set() {
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? Data("\(Date().timeIntervalSince1970)".utf8).write(to: file, options: .atomic)
    }

    /** Whether the server confirmed a list after the last change. Pictures don't change with it. */
    func allows(_ saved: SavedAnswer) -> Bool {
        if saved.type.hasPrefix("image/") { return true }
        guard let data = try? Data(contentsOf: file), let changed = TimeInterval(String(decoding: data, as: UTF8.self))
        else { return true }
        return saved.checkedAt.timeIntervalSince1970 >= changed
    }
}
