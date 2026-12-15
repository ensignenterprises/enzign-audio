import EnzignAPI
import Foundation

public typealias LibraryRoot = Components.Schemas.LibraryRoot
public typealias LibraryRootList = Components.Schemas.LibraryRootList
public typealias LibraryKind = Components.Schemas.LibraryKind

/** What this device may do with the server's library folders. */
public enum FolderAccess: Equatable, Sendable {
    case loading
    /** The paired profile is not an admin, so folder settings stay hidden. */
    case notOwner
    case unavailable
    case owner(LibraryRootList)

    /** Maps the result of listing library folders to what the app shows. */
    public init(_ result: Result<LibraryRootList, Error>) {
        switch result {
        case let .success(list): self = .owner(list)
        case let .failure(error): self = error.serverStatus == 403 ? .notOwner : .unavailable
        }
    }

    public var isOwner: Bool {
        if case .owner = self { return true }
        return false
    }

    public var roots: [LibraryRoot] {
        if case let .owner(list) = self { return list.roots }
        return []
    }

    public var setupNeeded: Bool {
        if case let .owner(list) = self { return list.setupNeeded }
        return false
    }
}

/** Outcome of the last folder change, shown under the folder list. */
public enum FolderNotice: Equatable, Sendable {
    case scanStarted
    /** The folder was saved, but the scan to index it did not start. */
    case savedScanNotStarted
    case failed
    case server(String)

    public init(failure error: Error) {
        self = error.serverStatusError?.detail.map(FolderNotice.server) ?? .failed
    }
}
