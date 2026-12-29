import EnzignAPI
import EnzignCore
import Foundation
import Observation
import UIKit

/** A paginated shelf of albums or books, loaded a page at a time. */
typealias Shelf = PagedItems<ShelfEntry>

extension PagedItems where Item == ShelfEntry {
    convenience init(connection: DeviceConnection, fetch: @escaping (Client, Int) async throws -> Page<ShelfEntry>) {
        self.init(joined: { before, page in
            // A saved page can overlap one that is newer.
            var seen = Set(before.map(\.id))
            return before + page.filter { seen.insert($0.id).inserted }
        }, fetch: { offset, show in
            try await connection.savedFirst({ try await fetch($0, offset) }, show: show)
        })
    }

    var entries: [ShelfEntry] { items }
}

/**
 * The library of one approved connection: shelves, the profile's recents,
 * progress and favorites, and admin folder settings. Dropped when the
 * pairing changes, so nothing leaks between servers or profiles.
 */
@MainActor
@Observable
final class LibrarySession {
    let connection: DeviceConnection
    let waves = SongWaves()
    let albums: Shelf
    let books: Shelf
    let favorites: FavoritesModel
    let folders: FoldersModel
    let playlists: PlaylistsModel
    let household: HouseholdModel
    let uploads: UploadsModel
    let updates: ServerUpdates
    let artwork: LibraryArtwork<UIImage>
    /** Nil for the library inside this app, which is already on the device. */
    let downloads: Downloads?
    private var listed: (entries: [ShelfEntry], at: Date) = ([], .distantPast)
    private var plays: [Play]
    @ObservationIgnored private let log: PlayLog
    @ObservationIgnored private var sendingPlays: Task<Void, Never>?
    @ObservationIgnored private var morePlays = false
    /** The server's list, with what this device played since on top. */
    var recent: [ShelfEntry] { recentEntries(listed: listed.entries, listedAt: listed.at, plays: plays) }
    let unsentPlaces: UnsentPlaces
    let sharedBooks: SharedBooks
    private(set) var continuing: [ShelfEntry] = []
    /** Increases when something moves between music and stories. */
    private(set) var moves = 0
    /** Whether the server is recent enough for this app, and this app for the server. */
    private(set) var fit: ServerFit = .ok
    /** Increases with every change that this app knows of. */
    private(set) var changes = 0
    let songs: SongList
    let storyFiles: SongList
    var setupOpen = false
    private let defaults: DefaultsStore

    var client: Client { connection.client }

    init(
        connection: DeviceConnection, defaults: DefaultsStore, imports: (any ImportStore)? = nil,
        metered: @escaping () -> Bool = { false }
    ) {
        self.connection = connection
        self.defaults = defaults
        let log = PlayLog(store: defaults, pairingKey: connection.storageKey)
        self.log = log
        plays = log.plays
        unsentPlaces = UnsentPlaces(store: defaults, pairingKey: connection.storageKey)
        let client = connection.client
        songs = SongList(connection: connection, spoken: false)
        storyFiles = SongList(connection: connection, spoken: true)
        albums = Shelf(connection: connection) { client, offset in
            let page = try await client.listLibraryAlbums(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items.map(ShelfEntry.init), next: page.nextOffset)
        }
        books = Shelf(connection: connection) { client, offset in
            let page = try await client.listLibraryBooks(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items.map(ShelfEntry.init), next: page.nextOffset)
        }
        favorites = FavoritesModel(client: client)
        folders = FoldersModel(client: client)
        playlists = PlaylistsModel(client: client)
        household = HouseholdModel(client: client)
        updates = ServerUpdates(client: client)
        uploads = UploadsModel(client: client, onDevice: connection.onDevice, store: imports)
        artwork = LibraryArtwork(client: client)
        downloads = connection.downloads.map {
            Downloads(folder: $0, client: client, fetcher: AudioFetcher(routes: connection.routes), metered: metered)
        }
        sharedBooks = SharedBooks(client: client, folder: connection.bookFolder, waitsForWifi: { [downloads] in
            downloads?.mustWaitForWifi ?? false
        }, extract: ReaderSource.extract)
    }

    /** Whether the library inside this app has loaded and holds nothing yet. */
    var emptyOnDevice: Bool {
        connection.onDevice && [albums, books].allSatisfy { $0.entries.isEmpty && $0.next == nil && !$0.failed }
    }

    /**
     * Deletes imported files from the library inside this app; a server
     * refuses. Returns the tracks that are gone.
     */
    func delete(_ tracks: [LibraryTrack]) async -> [LibraryTrack] {
        var gone: [LibraryTrack] = []
        for track in tracks {
            do {
                _ = try await client.deleteLibraryTrack(path: .init(trackId: track.id)).noContent
                gone.append(track)
            } catch {
                if error.serverStatus == 404 { gone.append(track) }
            }
        }
        if !gone.isEmpty {
            await libraryChanged()
            // Recents and favorites drop what was deleted.
            await refreshListening()
            await favorites.refresh()
        }
        return gone
    }

    /** Loads everything the home screen shows. */
    func start() async {
        // Establish the engine's pinned loopback connection with one read
        // before the other shelves compete for a cold TLS handshake.
        let local = connection.onDevice
        if local { await albums.loadMore() }
        async let albumShelf: Void = local ? () : albums.loadMore()
        async let bookShelf: Void = books.loadMore()
        async let listening: Void = refreshListening()
        async let liked: Void = favorites.refresh()
        async let roots: Void = folders.refresh()
        async let version: Void = checkServer()
        _ = await (albumShelf, bookShelf, listening, liked, roots, version)
        if folders.access.setupNeeded, !setupDismissed { setupOpen = true }
        await downloads?.start()
        await uploads.resume()
    }

    /** The server doesn't answer. The shelves can show from this device then. */
    var offline: Bool { fit == .noAnswer || albums.failed || books.failed }

    /** Run again when the app comes back, as after an update. */
    func checkServer() async {
        guard !connection.onDevice else { return }
        let info = try? await client.getSystemInfo().ok.body.json
        // A check that was called off says nothing about the server.
        guard info != nil || !Task.isCancelled else { return }
        fit = info.map { ServerFit($0) } ?? .noAnswer
    }

    func refreshListening() async {
        await sendPlays()
        let asked = Date()
        if let list = try? await client.listRecents(query: .init(limit: 40)).ok.body.json {
            listed = (list.items.compactMap(\.entry), asked)
        }
        if let list = try? await client.listProgress(query: .init(state: ._continue, limit: 40)).ok.body.json {
            continuing = list.items.compactMap { $0.book.map(ShelfEntry.continueListening) }
        }
    }

    /** The player started [entry], from whichever page, so it moves to the top of recents. */
    func played(_ entry: ShelfEntry) {
        log.record(entry)
        plays = log.plays
        Task { await sendPlays() }
    }

    /** Plays that can't be sent wait on this device for the next time. */
    func sendPlays() async {
        morePlays = true
        if sendingPlays == nil {
            // Its own task, because the page that asked can go away.
            sendingPlays = Task {
                while morePlays {
                    morePlays = false
                    await log.flush(client)
                }
                sendingPlays = nil
                plays = log.plays
            }
        }
        await sendingPlays?.value
    }

    /** Moves an item for the whole server and returns the story or album that holds it, or nil if it did not move. */
    func move(_ kind: Operations.MoveLibraryItem.Input.Path.KindPayload, _ id: String, to target: LibraryKind) async -> String? {
        let request = Operations.MoveLibraryItem.Input(
            path: .init(kind: kind, itemId: id), body: .json(.init(kind: target))
        )
        guard let placed = try? await client.moveLibraryItem(request).ok.body.json else { return nil }
        connection.libraryChanged()
        moves += 1
        return placed.itemId
    }

    /** Shelves reload after folders change, so they show what a scan found. */
    func libraryChanged() async {
        connection.libraryChanged()
        changes += 1
        await albums.reload()
        await books.reload()
    }

    private var setupKey: String { "setup-dismissed-" + connection.storageKey }

    private var lastReadKey: String { "reader.lastShared." + connection.storageKey }

    var lastSharedBook: String? {
        get { defaults.data(forKey: lastReadKey).map { String(decoding: $0, as: UTF8.self) } }
        set { defaults.set(newValue.map { Data($0.utf8) }, forKey: lastReadKey) }
    }

    var setupDismissed: Bool { defaults.data(forKey: setupKey) != nil }

    func finishSetup() {
        defaults.set(Data([1]), forKey: setupKey)
        setupOpen = false
        Task { await libraryChanged() }
    }
}
