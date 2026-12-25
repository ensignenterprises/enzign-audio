import EnzignCore
import Foundation

/**
 * A file chosen in the system picker, by itself or in a folder. Each read opens
 * it afresh, so choosing hundreds of songs doesn't hold hundreds of files open.
 * Coordinating the read downloads a file that is still in iCloud.
 */
struct PickedFile: UploadSource {
    let name: String
    let size: Int64
    let folders: [String]
    /** What the user gave access to: the file, or the folder it is in. */
    let grant: URL
    /** The place below [grant]. Empty when that is the file itself. */
    let path: String

    private var url: URL { path.isEmpty ? grant : grant.appending(path: path, directoryHint: .notDirectory) }

    init(name: String, size: Int64, folders: [String], grant: URL, path: String) {
        self.name = name
        self.size = size
        self.folders = folders
        self.grant = grant
        self.path = path
    }

    init?(_ url: URL) {
        guard let size = url.withAccess({ try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize }) else { return nil }
        self.init(name: url.lastPathComponent, size: Int64(size), folders: [], grant: url, path: "")
    }

    /** Everything inside a chosen folder. */
    static func folder(_ url: URL) -> AudioPick {
        let listing = url.withAccess { FolderListing(url) }
        let files = listing.files.map { file in
            let name = file.url.lastPathComponent
            return PickedFile(
                name: name, size: file.size, folders: [url.lastPathComponent] + file.folders,
                grant: url, path: (file.folders + [name]).joined(separator: "/")
            )
        }
        return AudioPick(files: files, folder: url.standardizedFileURL.path, inCloud: listing.inCloud)
    }

    func read(at offset: Int64, count: Int) async throws -> Data {
        try grant.withAccess { try read(url, offset, count) }
    }

    private func read(_ url: URL, _ offset: Int64, _ count: Int) throws -> Data {
        var failure: NSError?
        var result: Result<Data, Error> = .failure(CocoaError(.fileReadUnknown))
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &failure) { actual in
            result = Result {
                let handle = try FileHandle(forReadingFrom: actual)
                defer { try? handle.close() }
                // It may have been chosen long ago, before the app was closed.
                guard try handle.seekToEnd() == UInt64(size) else { throw CocoaError(.fileReadCorruptFile) }
                try handle.seek(toOffset: UInt64(offset))
                return try handle.read(upToCount: count) ?? Data()
            }
        }
        if let failure { throw failure }
        return try result.get()
    }
}

/** A file from the saved list that can't be found again, so adding it fails and says so. */
struct LostFile: UploadSource {
    let name: String
    let size: Int64

    func read(at _: Int64, count _: Int) async throws -> Data { throw CocoaError(.fileNoSuchFile) }
}

extension URL {
    /** Runs [body] with the access the user gave to a picked file or folder. */
    func withAccess<Value>(_ body: () throws -> Value) rethrows -> Value {
        let scoped = startAccessingSecurityScopedResource()
        defer { if scoped { stopAccessingSecurityScopedResource() } }
        return try body()
    }
}
