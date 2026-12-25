import Foundation

/** Everything inside a folder, with the folders each file is in. */
public struct FolderListing: Sendable {
    public struct File: Sendable {
        public let url: URL
        /** Names from below the listed folder down to the file's own folder. */
        public let folders: [String]
        public let size: Int64
        /** When the file last changed in any way. */
        public let changed: Date?
    }

    public private(set) var files: [File] = []
    /** Names of files that iCloud keeps a placeholder for. */
    public private(set) var inCloud: [String] = []

    /** Hidden files and folders are left out, and so are links, which can lead back here. */
    public init(_ root: URL) {
        list(root, [])
    }

    private static let keys: Set<URLResourceKey> = [
        .isDirectoryKey, .isRegularFileKey, .fileSizeKey, .contentModificationDateKey, .attributeModificationDateKey,
    ]

    /** A file as it is now, or nil when there is none. */
    static func file(_ url: URL, folders: [String]) -> File? {
        guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true, let size = values.fileSize
        else { return nil }
        let changed = [values.contentModificationDate, values.attributeModificationDate].compactMap { $0 }.max()
        return File(url: url, folders: folders, size: Int64(size), changed: changed)
    }

    private mutating func list(_ folder: URL, _ names: [String]) {
        let children = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: Array(Self.keys))) ?? []
        for child in children.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
            let name = child.lastPathComponent
            if name.hasPrefix(".") {
                if name.hasSuffix(".icloud") { inCloud.append(String(name.dropFirst().dropLast(".icloud".count))) }
            } else if let file = Self.file(child, folders: names) {
                files.append(file)
            } else if (try? child.resourceValues(forKeys: Self.keys))?.isDirectory == true {
                list(child, names + [name])
            }
        }
    }
}
