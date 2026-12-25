import EnzignCore
import Foundation

/**
 * The files still to be added, saved inside the on-device library's folder,
 * which it goes away with. Picked files stay readable through bookmarks.
 */
final class FileImportStore: ImportStore, @unchecked Sendable {
    private struct Saved: Codable {
        /** Bookmarks for what the user picked. A folder needs one, however many files it holds. */
        var grants: [Data]
        var files: [Entry]
    }

    private struct Entry: Codable {
        /** An index into the grants, or nil for a file a computer put in the app's own folder. */
        var grant: Int?
        var path: String
        var size: Int64
        var rootId: String
        var folder: String?
        var fileName: String
    }

    /** Left free, as downloads do. */
    private static let spare: Int64 = 200 << 20

    private let file: URL
    private let computerFolder: URL
    private let lock = NSLock()
    private var bookmarks: [URL: Data] = [:]

    init(folder: URL = OnDeviceEngine.libraryFolder, computerFolder: URL = .documentsDirectory) {
        file = folder.appending(path: "adding.json", directoryHint: .notDirectory)
        self.computerFolder = computerFolder
    }

    func read() -> [PendingImport] {
        guard let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode(Saved.self, from: data) else { return [] }
        let grants = saved.grants.map { bookmark -> URL? in
            var stale = false
            return try? URL(resolvingBookmarkData: bookmark, bookmarkDataIsStale: &stale)
        }
        return saved.files.compactMap { entry in
            source(entry, grants).map {
                PendingImport(source: $0, request: .init(
                    rootId: entry.rootId, fileName: entry.fileName, folder: entry.folder, size: entry.size
                ))
            }
        }
    }

    private func source(_ entry: Entry, _ grants: [URL?]) -> (any UploadSource)? {
        let lost = LostFile(name: entry.fileName, size: entry.size)
        guard let index = entry.grant else {
            // A file that is gone was added just before the app closed. One that changed is offered again.
            return ComputerFile(path: entry.path, size: entry.size, root: computerFolder)
        }
        guard grants.indices.contains(index), let grant = grants[index] else { return lost }
        // The folders only decide where a file goes, which the request already says.
        return PickedFile(name: entry.fileName, size: entry.size, folders: [], grant: grant, path: entry.path)
    }

    func write(_ left: [PendingImport]) {
        lock.withLock {
            guard !left.isEmpty else {
                bookmarks = [:]
                try? FileManager.default.removeItem(at: file)
                return
            }
            var saved = Saved(grants: [], files: [])
            var indexes: [URL: Int] = [:]
            for item in left {
                var entry = Entry(
                    grant: nil, path: "", size: item.request.size, rootId: item.request.rootId,
                    folder: item.request.folder, fileName: item.request.fileName
                )
                if let picked = item.source as? PickedFile {
                    guard let bookmark = bookmark(picked.grant) else { continue }
                    if indexes[picked.grant] == nil {
                        indexes[picked.grant] = saved.grants.count
                        saved.grants.append(bookmark)
                    }
                    entry.grant = indexes[picked.grant]
                    entry.path = picked.path
                } else if let copied = item.source as? ComputerFile {
                    entry.path = copied.path
                } else {
                    continue
                }
                saved.files.append(entry)
            }
            // Without a list, adding still goes on while the app is open.
            try? JSONEncoder().encode(saved).write(to: file, options: .atomic)
        }
    }

    private func bookmark(_ url: URL) -> Data? {
        if let known = bookmarks[url] { return known }
        let made = url.withAccess { try? url.bookmarkData() }
        bookmarks[url] = made
        return made
    }

    func hasRoom(for bytes: Int64) -> Bool {
        let values = try? FileManager.default.attributesOfFileSystem(forPath: file.deletingLastPathComponent().path)
        guard let free = (values?[.systemFreeSize] as? NSNumber)?.int64Value else { return true }
        return free >= bytes + Self.spare
    }
}
