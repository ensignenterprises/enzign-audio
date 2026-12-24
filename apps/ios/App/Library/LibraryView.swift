import EnzignCore
import SwiftUI

/** Places the More tab and the search button lead to. */
enum LibraryRoute: Hashable {
    case search(String)
    case albums
    case stories
    case recents
    case artists
    case artist(String, String)
    case collection(ShelfEntry)
    case storyGroups(StoryCredit)
    case storyGroup(StoryCredit, String, String)
    case storyAuthor(String, String)
    case audioFolders(Bool)
    case favorites
    case playlists
    case playlist(String, String)
    case folders
    case uploads
    case household
    case reader
    case spotify
    case licenses
    case downloads
    case appleMusic
    case updates
}

private enum LibraryTab: Hashable {
    case library, albums, songs, stories, more
}

/** The paired library: five tabs, with the now-playing bar above them. */
struct LibraryView: View {
    @Environment(AppModel.self) private var app
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @State private var selectedTab: LibraryTab = .library
    @State private var paths: [LibraryTab: NavigationPath] = [:]
    @State private var playerDestination: LibraryRoute?

    var body: some View {
        @Bindable var playback = playback
        Group {
            if session.setupOpen, session.folders.access.isOwner {
                LibrarySetupView()
            } else {
                if #available(iOS 26.1, *) {
                    tabs.tabViewBottomAccessory(isEnabled: app.barSource != nil) { PlaybackBar() }
                } else {
                    tabs
                }
            }
        }
        .task { await session.start() }
        .task(id: session.folders.access.isOwner) {
            if session.folders.access.isOwner, !session.connection.onDevice { await session.updates.follow() }
        }
        .onChange(of: session.folders.changes) { Task { await session.libraryChanged() } }
        .onChange(of: session.uploads.changes) { Task { await session.libraryChanged() } }
        .onChange(of: session.moves) {
            Task {
                await session.libraryChanged()
                await session.refreshListening()
            }
        }
        .sheet(isPresented: $playback.showPlayer, onDismiss: openPlayerDestination) {
            FullPlayerView(open: { route in
                playerDestination = route
                playback.showPlayer = false
            })
        }
    }

    private var tabs: some View {
        TabView(selection: $selectedTab) {
            tab(.library, "Library", "books.vertical") { HomeView() }
            tab(.albums, "Albums", "square.stack") { AlbumsView() }
            tab(.songs, "Songs", "music.note") { AudioFolderView(spoken: false, songsOnly: true) }
            tab(.stories, "Stories", "book") { StoriesView() }
            tab(.more, "More", "ellipsis.circle") { MoreView() }
        }
    }

    private func openPlayerDestination() {
        guard let route = playerDestination else { return }
        playerDestination = nil
        paths[selectedTab, default: NavigationPath()].append(route)
    }

    private func tab<Content: View>(
        _ tab: LibraryTab, _ title: String, _ image: String, @ViewBuilder content: () -> Content
    ) -> some View {
        NavigationStack(path: Binding(get: { paths[tab] ?? NavigationPath() }, set: { paths[tab] = $0 })) {
            content()
                .libraryDestinations()
                .background(Theme.background)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if PlaybackBarPlacement.current(paired: true) == .insideTab {
                PlaybackBar().background(Theme.surface)
            }
        }
        .tabItem { Label(title, systemImage: image) }
        .tag(tab)
    }
}

extension View {
    /** Where shelves, rows and the More list navigate to. */
    func libraryDestinations() -> some View {
        navigationDestination(for: ShelfEntry.self) { entry in
            if entry.folderCard, let folder = entry.folder {
                StoryFolderDetailView(folder: folder)
            } else {
                CollectionDetailView(entry: entry.page)
            }
        }
            .navigationDestination(for: LibraryRoute.self) { route in
                switch route {
                case let .search(query): SearchView(initial: query)
                case .albums: AlbumsView()
                case .stories: StoriesView()
                case .recents: RecentsView()
                case .artists: ArtistsView()
                case let .artist(id, name): ArtistDetailView(artistId: id, name: name)
                case let .collection(entry): CollectionDetailView(entry: entry)
                case let .storyGroups(credit): StoryGroupsView(credit: credit)
                case let .storyGroup(credit, id, name): StoryGroupView(credit: credit, id: id, name: name)
                case let .storyAuthor(bookId, name): StoryAuthorView(bookId: bookId, name: name)
                case let .audioFolders(spoken): AudioFolderView(spoken: spoken)
                case .favorites: FavoritesView()
                case .playlists: PlaylistsView()
                case let .playlist(id, name): PlaylistDetailView(id: id, name: name)
                case .folders: LibraryFoldersView()
                case .uploads: UploadsView()
                case .household: HouseholdView()
                case .reader: ReaderShelfView()
                case .spotify: SpotifyView()
                case .appleMusic: AppleMusicView()
                case .licenses: LicensesView()
                case .updates: UpdatesView()
                case .downloads: DownloadsDestination()
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink(value: LibraryRoute.search("")) {
                        Image(systemName: "magnifyingglass").accessibilityLabel("Search")
                    }
                }
            }
    }
}

private struct DownloadsDestination: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        if let downloads = session.downloads { DownloadsView(downloads: downloads) }
    }
}

struct HomeView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        ScrollView {
            if session.emptyOnDevice { OnDeviceStart() } else { shelves }
        }
        .refreshable {
            await session.checkServer()
            await session.refreshListening()
            await session.libraryChanged()
        }
        // Another device may have played something since this page last showed.
        .task { await session.refreshListening() }
        .navigationTitle("Library")
    }

    private var shelves: some View {
        LazyVStack(alignment: .leading, spacing: 0) {
            UpdateNotice(updates: session.updates)
            ServerFitNotice(fit: session.fit, owner: session.folders.access.isOwner)
            if session.offline, session.downloads?.library.collections.isEmpty == false {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Your server can’t be reached. Your downloads still play.").foregroundStyle(Theme.ivory)
                    NavigationLink("Open downloads", value: LibraryRoute.downloads).foregroundStyle(Theme.gold)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
                .background(Theme.surfaceVariant, in: RoundedRectangle(cornerRadius: 12))
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
            }
            if !session.continuing.isEmpty {
                Text("Continue listening").font(Theme.serif(24)).padding(.horizontal, 20).padding(.top, 16).padding(.bottom, 8)
                CoverStrip(entries: session.continuing)
            }
            if let recent = session.recent.first {
                NavigationLink(value: recent) {
                    HStack(spacing: 18) {
                        CoverArt(title: recent.title, book: recent.isBook, item: recent.cover, edge: recent.isBook ? 106 / bookRatio : 106)
                            .frame(width: 106, height: recent.isBook ? 106 / bookRatio : 106)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(recent.title).font(Theme.serif(24)).foregroundStyle(Theme.ivory).lineLimit(2)
                            if let artist = recent.artist { Text(artist).foregroundStyle(Theme.muted).lineLimit(1) }
                            Text("Recently played").font(.caption).foregroundStyle(Theme.gold).padding(.top, 8)
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                }
                .buttonStyle(.plain)
            }
            SectionLink(title: "Albums", route: .albums)
            shelf(session.albums)
            SectionLink(title: "Stories", route: .stories)
            shelf(session.books, grouped: true)
            NavigationLink(value: LibraryRoute.reader) {
                Label("Reader", systemImage: "text.book.closed")
                    .frame(maxWidth: .infinity, minHeight: 56)
            }
            if session.recent.count > 1 {
                SectionLink(title: "Recents", route: .recents)
                ForEach(session.recent.dropFirst().prefix(10)) { entry in
                    CompactRow(entry: entry)
                }
            }
        }
        .padding(.bottom, 24)
    }

    @ViewBuilder
    private func shelf(_ shelf: Shelf, grouped: Bool = false) -> some View {
        if shelf.entries.isEmpty {
            ShelfFooter(shelf: shelf).padding(.horizontal, 20)
        } else {
            CoverStrip(entries: grouped ? storyCards(shelf.entries) : shelf.entries)
        }
    }
}

/** A list row outside a List, for the home screen's recents. */
private struct CompactRow: View {
    let entry: ShelfEntry

    var body: some View {
        NavigationLink(value: entry) {
            HStack(spacing: 14) {
                CoverArt(title: entry.title, book: entry.isBook, item: entry.cover, edge: 48)
                    .frame(width: entry.isBook ? 38 : 48, height: 48)
                VStack(alignment: .leading) {
                    Text(entry.title).foregroundStyle(Theme.ivory).lineLimit(1)
                    if let artist = entry.artist { Text(artist).font(.caption).foregroundStyle(Theme.muted).lineLimit(1) }
                }
                Spacer()
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 6)
        }
        .buttonStyle(.plain)
    }
}

struct AlbumsView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        ShelfList(shelf: session.albums).navigationTitle("Albums")
    }
}

struct StoriesView: View {
    @Environment(LibrarySession.self) private var session

    // A SwiftUI List can activate every NavigationLink in a single row.
    // Generate one row per destination, including on compact iPhones.
    static let shortcuts: [(title: String, icon: String, route: LibraryRoute)] = [
        ("Reader", "text.book.closed", .reader),
        ("Story folders", "folder", .audioFolders(true)),
        ("Authors", "person", .storyGroups(.authors)),
        ("Narrators", "mic", .storyGroups(.narrators)),
        ("Series", "books.vertical", .storyGroups(.series)),
    ]

    var body: some View {
        ShelfList(shelf: session.books, grouped: true)
            .navigationTitle("Stories")
    }
}

struct RecentsView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        List {
            if session.recent.isEmpty {
                Text("Music and books you play show up here.").foregroundStyle(Theme.muted).listRowBackground(Theme.background)
            }
            ForEach(session.recent) { ShelfRow(entry: $0) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .refreshable { await session.refreshListening() }
        .task { await session.refreshListening() }
        .navigationTitle("Recents")
    }
}
