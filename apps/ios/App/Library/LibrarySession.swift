import EnzignAPI
import EnzignCore
import Foundation
import Observation

typealias Me = Components.Schemas.Me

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
    private(set) var me: Me?
    private(set) var recent: [ShelfEntry] = []
    private(set) var continuing: [ShelfEntry] = []
    var setupOpen = false
    private let defaults: DefaultsStore

    var client: Client { connection.client }

    init(connection: DeviceConnection, defaults: DefaultsStore) {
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
    }

    /** Loads everything the home screen shows. */
    func start() async {
        async let profile: Void = loadProfile()
        async let albumShelf: Void = albums.loadMore()
        async let bookShelf: Void = books.loadMore()
        async let listening: Void = refreshListening()
        async let liked: Void = favorites.refresh()
        async let roots: Void = folders.refresh()
        _ = await (profile, albumShelf, bookShelf, listening, liked, roots)
        if folders.access.setupNeeded, !setupDismissed { setupOpen = true }
    }

    func loadProfile() async {
        me = try? await client.getMe().ok.body.json
    }

    func refreshListening() async {
        if let list = try? await client.listRecents(query: .init(limit: 40)).ok.body.json {
            recent = list.items.compactMap(\.entry)
        }
        if let list = try? await client.listProgress(query: .init(state: ._continue, limit: 40)).ok.body.json {
            continuing = list.items.compactMap { $0.book.map(ShelfEntry.init) }
        }
    }

    /** Records that the profile played [entry], so it moves to the top of recents. */
    func listened(_ entry: ShelfEntry) {
        recent = [entry] + recent.filter { $0.id != entry.id }
        Task { _ = try? await client.markPlayed(path: .init(kind: entry.kind, itemId: entry.itemId)) }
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
