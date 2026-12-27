import EnzignCore
import SwiftUI

/** The profile's playlists: create, rename and delete. */
struct PlaylistsView: View {
    @Environment(LibrarySession.self) private var session
    @State private var naming: NameRequest?

    var body: some View {
        let playlists = session.playlists
        List {
            if playlists.failed {
                RetryRow(message: "Couldn’t load playlists.") { Task { await playlists.refresh() } }
                    .listRowBackground(Theme.background)
            } else if playlists.loaded, playlists.items.isEmpty {
                Text("Make a playlist, then add tracks from any album.").foregroundStyle(Theme.muted)
                    .listRowBackground(Theme.background)
            }
            ForEach(playlists.items, id: \.id) { playlist in
                NavigationLink(value: LibraryRoute.playlist(playlist.id, playlist.name)) {
                    VStack(alignment: .leading) {
                        Text(playlist.name).foregroundStyle(Theme.ivory)
                        Text("\(playlist.itemCount) \(playlist.itemCount == 1 ? "track" : "tracks")")
                            .font(.caption).foregroundStyle(Theme.muted)
                    }
                }
                .swipeActions {
                    Button("Delete", role: .destructive) { Task { await playlists.delete(playlist) } }
                    Button("Rename") { naming = NameRequest(playlist: playlist) }
                }
                .listRowBackground(Theme.background)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle("Playlists")
        .toolbar {
            Button { naming = NameRequest(playlist: nil) } label: {
                Image(systemName: "plus").accessibilityLabel("New playlist")
            }
        }
        .task { await playlists.refresh() }
        .refreshable { await playlists.refresh() }
        .sheet(item: $naming) { request in
            PlaylistNameSheet(title: request.playlist == nil ? "New playlist" : "Rename playlist", initial: request.playlist?.name ?? "") { name in
                if let playlist = request.playlist {
                    return await playlists.rename(playlist, to: name)
                }
                return await playlists.create(name)
            }
        }
    }
}

struct NameRequest: Identifiable {
    let id = UUID()
    let playlist: Playlist?
}

/** Asks for a playlist name of 1 to 100 characters. */
struct PlaylistNameSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let save: (String) async -> Bool
    @State private var name: String
    @State private var failed = false
    @State private var saving = false

    init(title: String, initial: String, save: @escaping (String) async -> Bool) {
        self.title = title
        self.save = save
        _name = State(initialValue: initial)
    }

    var body: some View {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        NavigationStack {
            Form {
                TextField("Name", text: $name)
                    .onChange(of: name) { name = String(name.prefix(100)) }
                if failed { Text("Couldn’t save the playlist. Try again.").foregroundStyle(Theme.error) }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        saving = true
                        Task {
                            if await save(trimmed) { dismiss() } else { failed = true }
                            saving = false
                        }
                    }
                    .disabled(trimmed.isEmpty || saving)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

/** The track an add sheet is open for. */
struct TrackRef: Identifiable {
    let id: String
}

/** Adds one track to a playlist, or to a new one. */
struct AddToPlaylistSheet: View {
    @Environment(LibrarySession.self) private var session
    @Environment(\.dismiss) private var dismiss
    let trackId: String
    @State private var creating = false
    @State private var failed = false

    var body: some View {
        let playlists = session.playlists
        NavigationStack {
            List {
                Button { creating = true } label: { Label("New playlist", systemImage: "plus") }
                if failed { Text("Couldn’t add the track. Try again.").foregroundStyle(Theme.error) }
                ForEach(playlists.items, id: \.id) { playlist in
                    Button(playlist.name) {
                        Task {
                            if await playlists.add([trackId], to: playlist) { dismiss() } else { failed = true }
                        }
                    }
                }
            }
            .navigationTitle("Add to playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .task { await playlists.refresh() }
            .sheet(isPresented: $creating) {
                PlaylistNameSheet(title: "New playlist", initial: "") { name in
                    let created = await playlists.create(name, tracks: [trackId])
                    if created { dismiss() }
                    return created
                }
            }
        }
    }
}
