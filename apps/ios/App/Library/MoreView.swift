import EnzignAPI
import EnzignCore
import SwiftUI

/** The profile and destinations in the More tab. */
struct MoreView: View {
    @Environment(AppModel.self) private var app
    @Environment(LibrarySession.self) private var session
    @State private var picking = false

    private var onDevice: Bool { session.connection.onDevice }
    private var isAdmin: Bool { app.pairing.identity?.profile.role == .admin && !onDevice }

    var body: some View {
        List {
            Button {
                app.clearPairingError()
                picking = true
            } label: {
                ProfilePickerRow(
                    name: app.pairing.activeEntry?.title ?? "Profiles", admin: isAdmin,
                    trailingIcon: "arrow.left.arrow.right", trailingLabel: "Switch profile"
                )
            }
            .foregroundStyle(.primary)

            Section {
                NavigationLink(value: LibraryRoute.recents) { Label("Recents", systemImage: "clock") }
                NavigationLink(value: LibraryRoute.artists) { Label("Artists", systemImage: "music.mic") }
                NavigationLink(value: LibraryRoute.audioFolders(false)) { Label("Tracks and folders", systemImage: "folder") }
                NavigationLink(value: LibraryRoute.search("")) { Label("Search", systemImage: "magnifyingglass") }
                NavigationLink(value: LibraryRoute.favorites) { Label("Favorites", systemImage: "heart") }
                NavigationLink(value: LibraryRoute.playlists) { Label("Playlists", systemImage: "music.note.list") }
                if session.downloads != nil {
                    NavigationLink(value: LibraryRoute.downloads) { Label("Downloads", systemImage: "arrow.down.circle") }
                }
                if session.uploads.allowed {
                    NavigationLink(value: LibraryRoute.uploads) {
                        Label(onDevice ? "Add music" : "Upload audio", systemImage: "plus")
                    }
                }
                if session.folders.access.isOwner, !onDevice {
                    NavigationLink(value: LibraryRoute.folders) { Label("Library folders", systemImage: "folder") }
                }
                if isAdmin {
                    NavigationLink(value: LibraryRoute.household) {
                        Label("Household", systemImage: "person.2")
                    }
                    .badge(session.household.pendingCount)
                    .accessibilityValue(session.household.pendingCount == 0 ? "" : "\(session.household.pendingCount) waiting")
                }
                NavigationLink(value: LibraryRoute.reader) { Label("Reader", systemImage: "text.book.closed") }
            }
            if !onDevice {
                QueueHandoff()
                ConnectionStatusView(routes: session.connection.routes)
            }
            if app.spotify != nil || app.appleMusic != nil {
                Section("Streaming") {
                    if app.spotify != nil {
                        NavigationLink(value: LibraryRoute.spotify) { Label("Spotify", systemImage: "music.note") }
                    }
                    if app.appleMusic != nil {
                        NavigationLink(value: LibraryRoute.appleMusic) { Label("Apple Music", systemImage: "music.quarternote.3") }
                    }
                }
            }
            AboutSection()
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("More")
        .task {
            if app.pairing.identity == nil { app.pairing.refreshIdentity() }
            await session.folders.refreshIfUnavailable()
            await session.uploads.refresh()
        }
        .task(id: isAdmin) {
            if isAdmin { _ = try? await session.household.refreshDevices() }
        }
        .sheet(isPresented: $picking) { ProfilePickerSheet() }
    }
}

/** Every artist, opening their credited tracks. */
struct ArtistsView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        PagedList { client, offset in
            let page = try await client.listLibraryArtists(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items, next: page.nextOffset)
        } row: { artist in
            NavigationLink(value: LibraryRoute.artist(artist.id, artist.name)) { Text(artist.name) }
        }
        .navigationTitle("Artists")
    }
}

/** Tracks and parts by title, artist or collection; a hit opens its album or book. */
struct SearchView: View {
    @Environment(LibrarySession.self) private var session
    @State private var query: String

    init(initial: String) {
        _query = State(initialValue: initial)
    }

    var body: some View {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        Group {
            if term.isEmpty {
                Text("Search for a track, artist or collection.")
                    .foregroundStyle(Theme.muted)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                PagedList(kept: false) { client, offset in
                    if offset == 0 { try await Task.sleep(nanoseconds: 300_000_000) }
                    let page = try await client.searchLibrary(query: .init(q: term, limit: 50, offset: offset)).ok.body.json
                    return Page(items: page.items, next: page.nextOffset)
                } row: { hit in
                    if let id = hit.albumId ?? hit.bookId {
                        NavigationLink(value: ShelfEntry(id: id, title: hit.collection, artist: hit.artist, isBook: hit.bookId != nil)) {
                            VStack(alignment: .leading) {
                                Text(hit.title).foregroundStyle(Theme.ivory)
                                Text(hit.collection).font(.caption).foregroundStyle(Theme.muted)
                            }
                        }
                    } else {
                        Text(hit.title)
                    }
                }
                .id(term)
            }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Track, artist or collection")
        .onChange(of: query) { query = String(query.prefix(200)) }
        .navigationTitle("Search")
    }
}

/**
 * A list that loads pages from [fetch] as its end comes into view. [kept] is
 * false for a search, which this device doesn't keep.
 */
struct PagedList<Item: Sendable & Equatable, Row: View>: View {
    @Environment(LibrarySession.self) private var session
    var kept = true
    let fetch: (Client, Int) async throws -> Page<Item>
    @ViewBuilder let row: (Item) -> Row
    @State private var items: [Item] = []
    @State private var next: Int? = 0
    @State private var failed = false
    @State private var loading = false

    var body: some View {
        List {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in row(item).listRowBackground(Theme.background) }
            Group {
                if failed {
                    RetryRow(message: "Couldn’t load the library.") { Task { await load() } }
                } else if next != nil {
                    ProgressView().frame(maxWidth: .infinity).task(id: next) { await load() }
                } else if items.isEmpty {
                    Text("No results").foregroundStyle(Theme.muted)
                }
            }
            .listRowBackground(Theme.background)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
    }

    private func load() async {
        guard !loading, let offset = next else { return }
        loading = true
        defer { loading = false }
        let before = items
        var last: Page<Item>?
        let show = { (page: Page<Item>) in
            items = before + page.items
            last = page
        }
        do {
            if kept {
                try await session.connection.savedFirst({ try await fetch($0, offset) }, show: show)
            } else {
                show(try await fetch(session.client, offset))
            }
            // Only now, because the view's task for the next page replaces this one.
            next = last?.next
            failed = false
        } catch {
            // The task of a row that scrolled away says nothing about the server. The next one starts over.
            items = before
            failed = !Task.isCancelled && !(error is CancellationError)
        }
    }
}
