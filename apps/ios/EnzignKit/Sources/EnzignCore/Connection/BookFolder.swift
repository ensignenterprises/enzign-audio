import Foundation

/** Where the books of one server are kept. Once closed it takes nothing more, so a removed server leaves nothing behind. */
public final class BookFolder: @unchecked Sendable {
    private let url: URL
    private let lock = NSLock()
    private var closed = false

    public init(url: URL) { self.url = url }

    func file(_ name: String) -> URL { url.appendingPathComponent(name) }

    func write(_ data: Data, to name: String) throws {
        try lock.withLock {
            guard !closed else { return }
            try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
            try data.write(to: file(name), options: .atomic)
        }
    }

    func keepOnly(_ names: Set<String>) {
        let manager = FileManager.default
        for name in (try? manager.contentsOfDirectory(atPath: url.path)) ?? [] where !names.contains(name) {
            try? manager.removeItem(at: file(name))
        }
    }

    public func close() { lock.withLock { closed = true } }
}
