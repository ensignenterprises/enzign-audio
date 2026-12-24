import EnzignAPI
import Foundation
import Observation
import OpenAPIRuntime

/** Why nothing is being downloaded although something is waiting. */
public enum DownloadHold: Sendable {
    case noConnection, mobileData, noSpace

    public var message: String {
        switch self {
        case .noConnection: "Waiting for your server. Downloads go on when it can be reached."
        case .mobileData: "Waiting for Wi-Fi."
        case .noSpace: "There isn’t enough free space on this device."
        }
    }
}

/**
 * Keeps albums, stories and playlists of one paired server on this device, a
 * file at a time while the app runs. What was chosen survives a restart and
 * follows changes on the server.
 */
@MainActor
@Observable
public final class Downloads {
    public private(set) var library: SavedLibrary
    /** The track arriving now and how much of it has. */
    public private(set) var current: SavedTrack?
    public private(set) var received: Int64 = 0
    public private(set) var hold: DownloadHold?

    @ObservationIgnored private let folder: DownloadFolder
    @ObservationIgnored private let client: Client
    @ObservationIgnored private let fetcher: any AudioFetching
    @ObservationIgnored private let metered: () -> Bool
    @ObservationIgnored private let patience: Duration
    @ObservationIgnored private var revision = 0
    @ObservationIgnored private var skipped: Set<String> = []
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var fetching: (id: String, task: Task<Fetched, Never>)?
    @ObservationIgnored private var pause: Task<Void, Never>?
    @ObservationIgnored private var closed = false

    public init(
        folder: DownloadFolder, client: Client, fetcher: any AudioFetching,
        patience: Duration = .seconds(5), metered: @escaping () -> Bool = { false }
    ) {
        self.folder = folder
        self.client = client
        self.fetcher = fetcher
        self.patience = patience
        self.metered = metered
        library = folder.library
    }

    /** Goes on where the last run stopped and picks up what changed on the server. */
    public func start() async {
        guard !library.collections.isEmpty else { return }
        let folder = folder
        if worker == nil { await Task.detached { folder.sweep() }.value }
        resume()
        for saved in library.collections {
            if let detail = try? await detail(saved.kind, saved.itemId) {
                await keep(saved.kind, saved.itemId, detail, isNew: false)
            }
        }
    }

    /** Returns false when the server can't say what is in it, or this device can't save it. */
    public func add(_ kind: SavedKind, _ itemId: String) async -> Bool {
        guard let detail = try? await detail(kind, itemId) else { return false }
        return await keep(kind, itemId, detail, isNew: true)
    }

    public func remove(_ id: String) async {
        await change { $0.remove(id) }
        if let fetching, library.tracks[fetching.id] == nil { fetching.task.cancel() }
    }

    public func useMobileData(_ allowed: Bool) async {
        await change { $0.mobileData = allowed }
        resume()
    }

    /** Tries again at once if something is waiting. */
    public func networkChanged() {
        if worker != nil { resume() }
    }

    /** Stops for good, keeping what is there. */
    public func close() {
        closed = true
        worker?.cancel()
        fetching?.task.cancel()
        pause?.cancel()
    }

    // MARK: Contents

    private struct Detail {
        let title: String
        let artist: String?
        let tracks: [LibraryTrack]
        let covers: [CoverItem]
        let json: Data
    }

    private func detail(_ kind: SavedKind, _ itemId: String) async throws -> Detail {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        switch kind {
        case .album:
            let detail = try await client.getLibraryAlbum(path: .init(albumId: itemId)).ok.body.json
            return try Detail(
                title: detail.album.title, artist: detail.album.artist, tracks: detail.tracks,
                covers: [CoverItem(.album, itemId)], json: encoder.encode(detail)
            )
        case .book:
            let detail = try await client.getLibraryBook(path: .init(bookId: itemId)).ok.body.json
            return try Detail(
                title: detail.book.title, artist: detail.book.author ?? detail.book.artist, tracks: detail.parts,
                covers: [CoverItem(.book, itemId)], json: encoder.encode(detail)
            )
        case .playlist:
            let detail = try await client.getPlaylist(path: .init(playlistId: itemId)).ok.body.json
            let tracks = detail.items.compactMap(\.track)
            var seen = Set<CoverItem>()
            let covers = tracks.map { QueueItem(track: $0, artist: nil, collection: nil, bookId: $0.bookId).cover }
            return try Detail(
                title: detail.playlist.name, artist: nil, tracks: tracks,
                covers: covers.filter { seen.insert($0).inserted }, json: encoder.encode(detail)
            )
        }
    }

    @discardableResult
    private func keep(_ kind: SavedKind, _ itemId: String, _ detail: Detail, isNew: Bool) async -> Bool {
        let id = SavedCollection.id(kind, itemId)
        // Someone may have removed it while the server was answering.
        guard isNew || library.collection(id) != nil, let path = DownloadFolder.detailPath(id) else { return true }
        let folder = folder
        do { try await Task.detached { try folder.saveAnswer(detail.json, for: path) }.value } catch {
            hold = .noSpace
            return false
        }
        var seen = Set<String>()
        let wanted = detail.tracks.filter { seen.insert($0.id).inserted }
            .map { SavedTrack(id: $0.id, title: $0.title, path: MediaFormats.path($0.mediaUrl)) }
        let collection = SavedCollection(
            kind: kind, itemId: itemId, title: detail.title, artist: detail.artist, tracks: wanted.map(\.id)
        )
        guard await change({ library in
            if isNew || library.collection(id) != nil { library.keep(collection, wanted: wanted) }
        }) else { return false }
        resume()
        for cover in detail.covers { await saveCover(cover) }
        return true
    }

    private func saveCover(_ item: CoverItem) async {
        let path = DownloadFolder.coverPath(item)
        guard !folder.hasAnswer(path), !closed,
              let body = try? await client.getLibraryCover(path: .init(kind: item.kind, itemId: item.id)).ok.body.jpeg,
              let picture = try? await Data(collecting: body, upTo: 4 << 20)
        else { return }
        // Without it the page draws its own cover.
        let folder = folder
        await Task.detached { try? folder.saveAnswer(picture, for: path) }.value
    }

    /** Returns false when the change can't be saved, as on a full disk. */
    @discardableResult
    private func change(_ edit: (inout SavedLibrary) -> Void) async -> Bool {
        edit(&library)
        revision += 1
        let (folder, changed, number) = (folder, library, revision)
        let saved = await Task.detached { (try? folder.save(changed, revision: number)) != nil }.value
        if !saved { hold = .noSpace }
        return saved
    }

    // MARK: Queue

    private func resume() {
        guard !closed else { return }
        skipped = []
        pause?.cancel()
        if worker == nil { worker = Task { await work() } }
    }

    private func work() async {
        var wait = patience
        while !closed, let track = library.nextWaiting(skipping: skipped) {
            if !library.mobileData, metered() { hold = .mobileData } else { hold = await fetch(track) }
            current = nil
            received = 0
            if hold == nil {
                wait = patience
            } else {
                let sleep = Task { _ = try? await Task.sleep(for: wait) }
                pause = sleep
                await sleep.value
                // Something woke it, so the next failure waits only a little again.
                wait = sleep.isCancelled ? patience : min(wait * 2, .seconds(120))
                pause = nil
            }
        }
        hold = nil
        worker = nil
    }

    /** Returns why the rest must wait, or nil to go on. */
    private func fetch(_ track: SavedTrack) async -> DownloadHold? {
        current = track
        received = 0
        hold = nil
        let download = UnfinishedDownload(track: track, folder: folder)
        let task = Task { [fetcher] in
            await fetcher.fetch(download) { total in
                Task { @MainActor [weak self] in
                    if self?.current?.id == track.id { self?.received = total }
                }
            }
        }
        fetching = (track.id, task)
        let fetched = await task.value
        fetching = nil
        // It was removed while it was arriving.
        guard library.tracks[track.id] != nil else {
            await change { _ in }
            return nil
        }
        switch fetched {
        case let .done(done): return await change { $0.update(done) } ? nil : .noSpace
        case .missing:
            var missing = track
            missing.state = .missing
            return await change { $0.update(missing) } ? nil : .noSpace
        case .refused:
            skipped.insert(track.id)
            return nil
        case .tryAgain: return .noConnection
        case .noSpace: return .noSpace
        }
    }
}
