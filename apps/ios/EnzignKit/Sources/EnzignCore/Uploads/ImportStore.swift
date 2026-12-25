import Foundation

/** A file still to be added to the library inside this app, and where it goes. */
public struct PendingImport: Sendable {
    public let source: any UploadSource
    public let request: UploadRequest

    public init(source: any UploadSource, request: UploadRequest) {
        self.source = source
        self.request = request
    }
}

/**
 * Remembers what is still to be added, so an import goes on after the app was
 * closed. It may run behind: the library doesn't store a file twice.
 */
public protocol ImportStore: Sendable {
    func read() -> [PendingImport]
    /** Replaces the list. An empty one lets go of the files. */
    func write(_ left: [PendingImport])
    func hasRoom(for bytes: Int64) -> Bool
}
