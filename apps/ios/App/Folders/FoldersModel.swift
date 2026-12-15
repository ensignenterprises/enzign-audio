import EnzignAPI
import EnzignCore
import Foundation
import Observation

typealias LibraryScan = Components.Schemas.LibraryScan
typealias ServerFolderList = Components.Schemas.ServerFolderList

/** Holds the server's library folders for an admin and applies changes. */
@MainActor
@Observable
final class FoldersModel {
    private(set) var access: FolderAccess = .loading
    private(set) var busy = false
    private(set) var notice: FolderNotice?
    /** Increases after a change's scan finishes, so shelves know to reload. */
    private(set) var changes = 0
    private let client: Client

    init(client: Client) {
        self.client = client
    }

    func refresh() async {
        do {
            let list = try await client.listLibraryRoots().ok.body.json
            access = FolderAccess(.success(list))
        } catch {
            access = FolderAccess(.failure(error))
        }
    }

    /** Checks again after a failed check, for example when More opens. */
    func refreshIfUnavailable() async {
        if access == .unavailable { await refresh() }
    }

    func browse(_ path: String?) async throws -> ServerFolderList {
        try await client.browseServerFolders(query: .init(path: path)).ok.body.json
    }

    func add(_ path: String, kind: LibraryKind) async {
        await change {
            _ = try await self.client.addLibraryRoot(body: .json(.init(path: path, kind: kind)))
            // Adding started a scan or queued one; this joins the running scan.
            guard let scan = try? await self.client.startLibraryScan().accepted.body.json else {
                return (.savedScanNotStarted, nil)
            }
            return (.scanStarted, scan)
        }
    }

    func remove(_ root: LibraryRoot) async {
        await change {
            _ = try await self.client.removeLibraryRoot(path: .init(rootId: root.id))
            return (nil, nil)
        }
    }

    func rescan() async {
        await change {
            (.scanStarted, try await self.client.startLibraryScan().accepted.body.json)
        }
    }

    private func change(_ request: @escaping () async throws -> (FolderNotice?, LibraryScan?)) async {
        guard !busy else { return }
        busy = true
        notice = nil
        var scan: LibraryScan?
        do {
            let result = try await request()
            notice = result.0
            scan = result.1
            changes += 1
        } catch {
            notice = FolderNotice(failure: error)
        }
        await refresh()
        busy = false
        if let scan { await awaitScan(scan) }
    }

    /** Waits for a scan to finish, then counts a change so shelves show what it found. */
    private func awaitScan(_ started: LibraryScan) async {
        var scan = started
        while scan.state == .running {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard let next = try? await client.getLibraryScan(path: .init(scanId: scan.id)).ok.body.json else { return }
            scan = next
        }
        changes += 1
    }
}
