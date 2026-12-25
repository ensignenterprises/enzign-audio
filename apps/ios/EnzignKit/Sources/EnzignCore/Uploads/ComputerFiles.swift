import Foundation
import Observation

/** A file someone copied into the app's own folder. */
public struct ComputerFile: UploadSource {
    public let name: String
    public let size: Int64
    public let folders: [String]
    public let origin: String?
    let root: URL
    private let changed: Date?

    /** Its place below the app's folder. */
    public var path: String { (folders + [name]).joined(separator: "/") }
    /** A new value each time, because a URL remembers what it read about its file. */
    private var url: URL { Self.url(folders + [name], root) }

    init(_ file: FolderListing.File, root: URL) {
        name = file.url.lastPathComponent
        size = file.size
        folders = file.folders
        changed = file.changed
        self.root = root
        // A folder of the same name copied later has another number.
        origin = folders.first.map { top in
            let attributes = try? FileManager.default.attributesOfItem(atPath: Self.url([top], root).path)
            return "\(top)\n\((attributes?[.systemFileNumber] as? NSNumber)?.uint64Value ?? 0)"
        }
    }

    /** Finds a file again by its [path]. Nil when it is gone. */
    public init?(path: String, size: Int64, root: URL) {
        let parts = path.split(separator: "/").map(String.init)
        guard !parts.isEmpty, !parts.contains(".."),
              let file = FolderListing.file(Self.url(parts, root), folders: Array(parts.dropLast())), file.size == size
        else { return nil }
        self.init(file, root: root)
    }

    private static func url(_ parts: [String], _ root: URL) -> URL { parts.reduce(root) { $0.appendingPathComponent($1) } }

    /** Whether nobody replaced or changed the file since it was found. */
    private var same: Bool {
        guard let now = FolderListing.file(url, folders: folders) else { return false }
        return now.size == size && now.changed == changed
    }

    public func read(at offset: Int64, count: Int) async throws -> Data {
        guard same else { throw ShortFile() }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(offset))
        return try handle.read(upToCount: count) ?? Data()
    }

    /** The library has its own copy now, and this one only takes space. A file that changed since stays. */
    public func added() {
        guard same else { return }
        try? FileManager.default.removeItem(at: url)
        // Remove the folders this leaves empty, up to the app's own.
        for depth in stride(from: folders.count, to: 0, by: -1) {
            let folder = Self.url(Array(folders.prefix(depth)), root)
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
