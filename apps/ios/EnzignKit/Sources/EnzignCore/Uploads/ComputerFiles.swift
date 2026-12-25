import Foundation
import Observation

/** A file someone copied into the app's own folder. */
public struct ComputerFile: UploadSource {
    public let name: String
    public let size: Int64
    public let folders: [String]
    let root: URL
    private let changed: Date?

    /** Its place below the app's folder. */
    public var path: String { (folders + [name]).joined(separator: "/") }
    private var url: URL { root.appendingPathComponent(path) }

    init(_ file: FolderListing.File, root: URL) {
        name = file.url.lastPathComponent
        size = file.size
        folders = file.folders
        changed = file.changed
        self.root = root
    }

    /** Finds a file again by its [path]. Nil when it is gone. */
    public init?(path: String, size: Int64, root: URL) {
        let parts = path.split(separator: "/").map(String.init)
        guard !parts.isEmpty, !parts.contains("..") else { return nil }
        let folder = parts.dropLast().reduce(root) { $0.appendingPathComponent($1) }
        guard let file = FolderListing(folder).files.first(where: { $0.folders.isEmpty && $0.url.lastPathComponent == parts.last }),
              file.size == size
        else { return nil }
        self.init(.init(url: file.url, folders: Array(parts.dropLast()), size: size, changed: file.changed), root: root)
    }

    public func read(at offset: Int64, count: Int) async throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(offset))
        return try handle.read(upToCount: count) ?? Data()
    }

    /** The library has its own copy now, and this one only takes space. A file that changed since stays. */
    public func added() {
        let folder = url.deletingLastPathComponent()
        guard let now = FolderListing(folder).files.first(where: { $0.folders.isEmpty && $0.url.lastPathComponent == name }),
              now.size == size, now.changed == changed
        else { return }
        try? FileManager.default.removeItem(at: url)
        // Remove the folders this leaves empty, up to the app's own.
        for depth in stride(from: folders.count, to: 0, by: -1) {
            let folder = folders.prefix(depth).reduce(root) { $0.appendingPathComponent($1) }
            guard (try? FileManager.default.contentsOfDirectory(atPath: folder.path))?.isEmpty == true else { return }
            try? FileManager.default.removeItem(at: folder)
        }
    }
}

/**
 * Audio waiting in the app's own folder, which a computer shows when the
 * device is connected, and the Files app always does.
 */
@MainActor
@Observable
public final class ComputerFiles {
    public private(set) var files: [ComputerFile] = []
    /** Some files changed a moment ago, so the computer may not be done. */
    public private(set) var copying = false
    private let root: URL
    private let settle: TimeInterval

    public init(root: URL, settle: TimeInterval = 4) {
        self.root = root
        self.settle = settle
    }

    public func refresh(_ extensions: [String]) async {
        let root = root
        let found = await Task.detached {
            FolderListing(root).files.filter { extensions.contains(UploadNames.fileExtension($0.url.lastPathComponent)) }
        }.value
        let recently = Date().addingTimeInterval(-settle)
        copying = found.contains { $0.changed.map { $0 > recently } ?? false }
        files = found.map { ComputerFile($0, root: root) }
    }

    /** Hands over everything that waits. Files in one folder stay together. */
    public func take() -> AudioPick {
        defer { files = [] }
        return AudioPick(files: files)
    }
}
