import EnzignCore
import Foundation

/**
 * A file chosen in the system picker. Each read opens it afresh, so choosing
 * hundreds of songs doesn't hold hundreds of files open. Coordinating the
 * read downloads a file that is still in iCloud.
 */
struct PickedFile: UploadSource {
    let name: String
    let size: Int64
    private let url: URL

    init?(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize else { return nil }
        self.url = url
        self.size = Int64(size)
        name = url.lastPathComponent
    }

    func read(at offset: Int64, count: Int) async throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        var failure: NSError?
        var result: Result<Data, Error> = .failure(CocoaError(.fileReadUnknown))
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &failure) { actual in
            result = Result {
                let handle = try FileHandle(forReadingFrom: actual)
                defer { try? handle.close() }
                try handle.seek(toOffset: UInt64(offset))
                return try handle.read(upToCount: count) ?? Data()
            }
        }
        if let failure { throw failure }
        return try result.get()
    }
}
