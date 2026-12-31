import EnzignAPI
import Foundation
import Observation
import OpenAPIRuntime

/** Why nothing is being downloaded although something is waiting. */
public enum DownloadHold: Sendable {
    case noConnection, mobileData, noSpace, serverTrouble

    public var message: String {
        switch self {
        case .noConnection: "Waiting for your server. Downloads go on when it can be reached."
        case .mobileData: "Waiting for Wi-Fi."
        case .noSpace: "There isn’t enough free space on this device."
        case .serverTrouble: "Your server couldn’t send some tracks. The app will try again later."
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
    /** Tracks to leave for later in this pass and why, and how often each one broke off. */
    @ObservationIgnored private var aside: [String: DownloadHold] = [:]
    @ObservationIgnored private var broken: [String: Int] = [:]
    /** How much room each track that didn't fit still needs, so it isn't fetched only to be thrown away again. */
    @ObservationIgnored private var needs: [String: Int64] = [:]
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var fetching: (id: String, task: Task<Fetched, Never>)?
    @ObservationIgnored private var pause: Task<Void, Never>?
    /** Something changed since the last try began, so don't wait before the next one. */
    @ObservationIgnored private var woken = false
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
        await sweep()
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
        await stopUnwanted()
        // The track that was arriving may have left its file.
        await sweep()
        // What didn't fit may fit now.
        if worker != nil { resume() }
    }

    public func useMobileData(_ allowed: Bool) async {
        await change { $0.mobileData = allowed }
        await stopUnwanted()
        resume()
    }

    /** Tries again at once if something is waiting. */
    public func networkChanged() {
        Task {
            await stopUnwanted()
            if worker != nil { resume() }
        }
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
        var seen = Set<String>()
        let wanted = detail.tracks.filter { seen.insert($0.id).inserted }
            .map { SavedTrack(id: $0.id, title: $0.title, path: MediaFormats.path($0.mediaUrl)) }
        let collection = SavedCollection(
            kind: kind, itemId: itemId, title: detail.title, artist: detail.artist, tracks: wanted.map(\.id),
            covers: detail.covers.map(DownloadFolder.coverPath)
        )
        guard await change({ library in
            if isNew || library.collection(id) != nil { library.keep(collection, wanted: wanted) }
        }) else { return false }
        let folder = folder
        do { try await Task.detached { try folder.saveAnswer(detail.json, for: path) }.value } catch {
            // Without it the page couldn't open offline.
            if isNew { await remove(id) }
            hold = .noSpace
            return false
        }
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

    private func sweep() async {
        let folder = folder
        await Task.detached { folder.sweep() }.value
    }

    // MARK: Queue

    /** Whether this connection costs money and nobody allowed that. */
    public var mustWaitForWifi: Bool { !library.mobileData && metered() }

    /** Tries everything that is waiting again, at once. */
    private func resume() {
        guard !closed else { return }
        aside = [:]
        broken = [:]
        woken = true
        pause?.cancel()
        if worker == nil { worker = Task { await work() } }
    }

    /** Stops the track that is arriving if nothing wants it any more, or if it has to wait for Wi-Fi. */
    private func stopUnwanted() async {
        guard let fetching, library.tracks[fetching.id] == nil || mustWaitForWifi else { return }
        fetching.task.cancel()
        _ = await fetching.task.value
    }

    private func work() async {
        var wait = patience
        while !closed {
            woken = false
            let track = library.nextWaiting(skipping: Set(aside.keys))
            if let track {
                if mustWaitForWifi { hold = .mobileData } else { hold = await fetch(track) }
            } else if library.nextWaiting(skipping: []) != nil {
                hold = aside.values.contains(.noSpace) ? .noSpace : .serverTrouble
            } else {
                break
            }
            current = nil
            received = 0
            if track == nil {
                await rest(patience * 60)
                aside = [:]
            } else if hold != nil {
                await rest(wait)
                // Something woke it, so the next failure waits only a little again.
                wait = woken ? patience : min(wait * 2, .seconds(120))
            } else {
                wait = patience
            }
        }
        hold = nil
        worker = nil
    }

    /** Waits, unless something changed since the last try began. */
    private func rest(_ duration: Duration) async {
        guard !woken, !closed else { return }
        let sleep = Task { _ = try? await Task.sleep(for: duration) }
        pause = sleep
        await sleep.value
        pause = nil
    }

    /** Returns why the rest must wait, or nil to go on. */
    private func fetch(_ track: SavedTrack) async -> DownloadHold? {
        if let needed = needs[track.id], let free = folder.freeSpace(), free < needed + UnfinishedDownload.spareBytes {
            return setAside(track, .noSpace)
        }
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
        // It was removed, or has to wait for Wi-Fi now.
        if task.isCancelled { return nil }
        switch fetched {
        case let .done(done): return await finish(done)
        case .missing:
            var missing = track
            missing.state = .missing
            return await finish(missing)
        case .failed: return setAside(track, .serverTrouble)
        case let .broken(progressed): return afterBreak(track, progressed: progressed)
        case .offline:
            // The connection can also break before the answer because of this file alone.
            let up = (try? await client.getHealth().ok) != nil
            return up ? afterBreak(track, progressed: false) : .noConnection
        case let .noSpace(needed):
            needs[track.id] = needed
            // A smaller one may still fit.
            return setAside(track, .noSpace)
        }
    }

    /** Lets the others go first. [reason] shows once nothing else is left to fetch. */
    private func setAside(_ track: SavedTrack, _ reason: DownloadHold) -> DownloadHold? {
        aside[track.id] = reason
        return nil
    }

    private func finish(_ track: SavedTrack) async -> DownloadHold? {
        broken[track.id] = nil
        return await change { $0.update(track) } ? nil : .noSpace
    }

    /**
     * One break is likely the network's. After several the others get a turn,
     * because the connection may break over this file alone.
     */
    private func afterBreak(_ track: SavedTrack, progressed: Bool) -> DownloadHold? {
        let times = progressed ? 0 : (broken[track.id] ?? 0) + 1
        broken[track.id] = times
        return times >= 3 ? setAside(track, .serverTrouble) : .noConnection
    }
}
