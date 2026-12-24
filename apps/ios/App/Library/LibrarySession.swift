import EnzignAPI
import EnzignCore
import Foundation
import Observation
import UIKit

/** A paginated shelf of albums or books, loaded a page at a time. */
@MainActor
@Observable
final class Shelf {
    private(set) var entries: [ShelfEntry] = []
    private(set) var loading = false
    private(set) var failed = false
    private(set) var next: Int? = 0
    private let fetch: (Int) async throws -> Page<ShelfEntry>

    init(fetch: @escaping (Int) async throws -> Page<ShelfEntry>) {
        self.fetch = fetch
    }

    func loadMore() async {
        guard !loading, let offset = next else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await fetch(offset)
            entries += page.items
            next = page.next
            failed = false
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }

    func reload() async {
        entries = []
        next = 0
        await loadMore()
    }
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
    let albums: Shelf
    let books: Shelf
    let favorites: FavoritesModel
    let folders: FoldersModel
    let playlists: PlaylistsModel
    let household: HouseholdModel
    let uploads: UploadsModel
    let artwork: LibraryArtwork<UIImage>
    /** Nil for the library inside this app, which is already on the device. */
    let downloads: Downloads?
    private(set) var recent: [ShelfEntry] = []
    private(set) var continuing: [ShelfEntry] = []
    /** Increases when something moves between music and stories. */
    private(set) var moves = 0
    /** Whether the server is recent enough for this app, and this app for the server. */
    private(set) var fit: ServerFit = .ok
    var setupOpen = false
    private let defaults: DefaultsStore

    var client: Client { connection.client }

    init(connection: DeviceConnection, defaults: DefaultsStore, metered: @escaping () -> Bool = { false }) {
        self.connection = connection
        self.defaults = defaults
        let client = connection.client
        albums = Shelf { offset in
            let page = try await client.listLibraryAlbums(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items.map(ShelfEntry.init), next: page.nextOffset)
        }
        books = Shelf { offset in
            let page = try await client.listLibraryBooks(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items.map(ShelfEntry.init), next: page.nextOffset)
        }
        favorites = FavoritesModel(client: client)
        folders = FoldersModel(client: client)
        playlists = PlaylistsModel(client: client)
        household = HouseholdModel(client: client)
        uploads = UploadsModel(client: client, onDevice: connection.onDevice)
        artwork = LibraryArtwork(client: client)
        downloads = connection.downloads.map {
            Downloads(folder: $0, client: client, fetcher: AudioFetcher(routes: connection.routes), metered: metered)
        }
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
        async let albumShelf: Void = albums.loadMore()
        async let bookShelf: Void = books.loadMore()
        async let listening: Void = refreshListening()
        async let liked: Void = favorites.refresh()
        async let roots: Void = folders.refresh()
        async let version: Void = checkServer()
        _ = await (albumShelf, bookShelf, listening, liked, roots, version)
        if folders.access.setupNeeded, !setupDismissed { setupOpen = true }
        await downloads?.start()
    }

    /** Run again when the app comes back, as after an update. A server that doesn't answer isn't judged. */
    func checkServer() async {
        guard !connection.onDevice, let info = try? await client.getSystemInfo().ok.body.json else { return }
        fit = ServerFit(info)
    }

    func refreshListening() async {
        if let list = try? await client.listRecents(query: .init(limit: 40)).ok.body.json {
            recent = list.items.compactMap(\.entry)
        }
        if let list = try? await client.listProgress(query: .init(state: ._continue, limit: 40)).ok.body.json {
            continuing = list.items.compactMap { $0.book.map(ShelfEntry.continueListening) }
        }
    }

    /** Records that the profile played [entry], so it moves to the top of recents. */
    func listened(_ entry: ShelfEntry) {
        recent = [entry] + recent.filter { $0.id != entry.id }
        Task { _ = try? await client.markPlayed(path: .init(kind: entry.kind, itemId: entry.itemId)) }
    }

    /** Moves an item for the whole server and returns the story or album that holds it, or nil if it did not move. */
    func move(_ kind: Operations.MoveLibraryItem.Input.Path.KindPayload, _ id: String, to target: LibraryKind) async -> String? {
        let request = Operations.MoveLibraryItem.Input(
            path: .init(kind: kind, itemId: id), body: .json(.init(kind: target))
        )
        guard let placed = try? await client.moveLibraryItem(request).ok.body.json else { return nil }
        moves += 1
        return placed.itemId
    }

    /** Shelves reload after folders change, so they show what a scan found. */
    func libraryChanged() async {
        await albums.reload()
        await books.reload()
    }

    private var setupKey: String { "setup-dismissed-" + connection.storageKey }

    var setupDismissed: Bool { defaults.data(forKey: setupKey) != nil }

    func finishSetup() {
        defaults.set(Data([1]), forKey: setupKey)
        setupOpen = false
        Task { await libraryChanged() }
    }
}
