import EnzignCore
import SwiftUI

/** The profile, the less-used places and pairing again. */
struct MoreView: View {
    @Environment(AppModel.self) private var app
    @Environment(LibrarySession.self) private var session
    @State private var confirmForget = false

    var body: some View {
        List {
            if let profile = session.me?.profile {
                Label(
                    profile.role == .admin ? "Paired as \(profile.displayName) (admin)" : "Paired as \(profile.displayName)",
                    systemImage: "person.crop.circle"
                )
                .foregroundStyle(Theme.muted)
            }
            Section {
                NavigationLink(value: LibraryRoute.artists) { Label("Artists", systemImage: "music.mic") }
                NavigationLink(value: LibraryRoute.search("")) { Label("Search", systemImage: "magnifyingglass") }
                NavigationLink(value: LibraryRoute.favorites) { Label("Favorites", systemImage: "heart") }
                NavigationLink(value: LibraryRoute.playlists) { Label("Playlists", systemImage: "music.note.list") }
                // Only admins can change what the server indexes.
                if session.folders.access.isOwner {
                    NavigationLink(value: LibraryRoute.folders) { Label("Library folders", systemImage: "folder") }
                }
                NavigationLink(value: LibraryRoute.reader) { Label("Reader", systemImage: "text.book.closed") }
            }
            ConnectionStatusView(routes: session.connection.routes)
            if app.spotify != nil || app.appleMusic != nil {
                // Streaming accounts sign in on this device only (ADR 0017).
                Section("Streaming") {
                    if app.spotify != nil {
                        NavigationLink(value: LibraryRoute.spotify) { Label("Spotify", systemImage: "music.note") }
                    }
                    if app.appleMusic != nil {
                        NavigationLink(value: LibraryRoute.appleMusic) { Label("Apple Music", systemImage: "music.quarternote.3") }
                    }
                }
            }
            Section {
                Button(role: .destructive) { confirmForget = true } label: {
                    Label("Pair again", systemImage: "rectangle.portrait.and.arrow.right")
                }
                if let error = app.pairingError {
                    Text(error).foregroundStyle(Theme.error)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("More")
        .task { await session.folders.refreshIfUnavailable() }
        .confirmationDialog("Pair again?", isPresented: $confirmForget, titleVisibility: .visible) {
            Button("Pair again", role: .destructive) { app.forget() }
        } message: {
            Text("This device forgets the server. You’ll need a new code from the server to listen again.")
        }
    }
}

/** Every artist, opening a search for their name. */
struct ArtistsView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        PagedList { offset in
            let page = try await session.client.listLibraryArtists(query: .init(limit: 50, offset: offset)).ok.body.json
            return Page(items: page.items, next: page.nextOffset)
        } row: { artist in
            NavigationLink(value: LibraryRoute.search(artist.name)) { Text(artist.name) }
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
                PagedList { offset in
                    if offset == 0 { try await Task.sleep(nanoseconds: 300_000_000) }
                    let page = try await session.client.searchLibrary(query: .init(q: term, limit: 50, offset: offset)).ok.body.json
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

/** A list that loads pages from [fetch] as its end comes into view. */
struct PagedList<Item: Sendable, Row: View>: View {
    let fetch: (Int) async throws -> Page<Item>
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
                    ProgressView().frame(maxWidth: .infinity).task { await load() }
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
        do {
            let page = try await fetch(offset)
            items += page.items
            next = page.next
            failed = false
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }
}
