import Foundation

/** A folder for each saved server with what can be downloaded again. */
public struct ServerCaches: Sendable {
    private let root: URL

    public init(root: URL) { self.root = root }

    func folder(for id: UUID) -> URL { root.appendingPathComponent(id.uuidString, isDirectory: true) }

    /** Takes the folder away at once, and deletes its thousands of files in the background. */
    @discardableResult
    func remove(_ id: UUID) -> Task<Void, Never> {
        let removed = root.appendingPathComponent("removed-" + UUID().uuidString, isDirectory: true)
        try? FileManager.default.moveItem(at: folder(for: id), to: removed)
        return Task.detached(priority: .utility) { try? FileManager.default.removeItem(at: removed) }
    }

    /** An app closed midway can leave a removed server's folder. */
    @discardableResult
    func sweep(keeping ids: [UUID]) -> Task<Void, Never> {
        let kept = Set(ids.map(\.uuidString))
        // Listed now, so that a server added meanwhile is safe.
        let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        let left = names.filter { !kept.contains($0) }.map { root.appendingPathComponent($0) }
        return Task.detached(priority: .utility) { left.forEach { try? FileManager.default.removeItem(at: $0) } }
    }
}
