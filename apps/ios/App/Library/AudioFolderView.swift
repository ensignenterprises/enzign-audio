import EnzignAPI
import EnzignCore
import SwiftUI

struct AudioFolderView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @State private var songs: [LibrarySong] = []
    @State private var path: [String] = []
    @State private var search = ""
    @State private var loading = true
    @State private var failed = false
    let spoken: Bool
    var songsOnly = false

    private var title: String { spoken ? "Story folders" : songsOnly ? "Songs" : "Tracks and folders" }
    private var kind: String { spoken ? "Stories" : "Music" }
    private var roots: [String] { AudioFolder([]).children(in: songs) }

    var body: some View {
        let folder = AudioFolder(path)
        let stories = spoken ? folder.stories(in: songs) : []
        let tracks = spoken ? stories.flatMap { $0 } : folder.music(in: songs, matching: search)
        List {
            if path.count > 0 {
                Button {
                    path.removeLast()
                } label: {
                    Label("Up one level", systemImage: "arrow.up")
                }
                .listRowBackground(Theme.background)
            }
            if loading {
                ProgressView().listRowBackground(Theme.background)
            } else if failed {
                RetryRow(message: "Couldn’t load the folders.") { Task { await load() } }.listRowBackground(Theme.background)
            } else {
                let children = songsOnly ? [] : folder.children(in: songs)
                ForEach(children, id: \.self) { child in
                    Button {
                        path.append(child)
                    } label: {
                        Label(path.isEmpty ? rootLabel(child) : child, systemImage: "folder")
                    }
                    .listRowBackground(Theme.background)
                }
                folderActions(tracks, stories: stories)
                ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                    if !spoken || track.matchesLibraryDetail(search) {
                        Button { play(tracks, at: index) } label: { AudioFileLabel(track: track) }
                            .buttonStyle(.plain)
                            .contextMenu { if !spoken { MusicQueueActions(track: track) } }
                            .listRowBackground(Theme.background)
                    }
                }
                if tracks.isEmpty && children.isEmpty {
                    Text("No matching audio").foregroundStyle(Theme.muted).listRowBackground(Theme.background)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle(path.count > 1 ? path.last ?? title : path.first.map(rootLabel) ?? title)
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always),
                    prompt: spoken ? "Title, author or story" : "Title, artist, album or codec")
        .task(id: session.moves) { await load() }
        .refreshable { await load() }
    }

    @ViewBuilder
    private func folderActions(_ tracks: [LibraryTrack], stories: [[LibraryTrack]]) -> some View {
        if !tracks.isEmpty {
            HStack {
                Button { play(tracks, at: 0) } label: { Label(songsOnly ? "Play all" : "Play folder", systemImage: "play.fill") }
                Button {
                    if spoken {
                        playback.playSpokenFolder(stories.shuffled().flatMap { $0 }, at: 0)
                    } else {
                        playback.playTracks(tracks, at: Int.random(in: tracks.indices), shuffle: true)
                    }
                } label: { Label(songsOnly ? "Shuffle all" : "Shuffle", systemImage: "shuffle") }
            }
            .buttonStyle(.bordered)
            .listRowBackground(Theme.background)
        }
    }

    private func play(_ tracks: [LibraryTrack], at index: Int) {
        if spoken { playback.playSpokenFolder(tracks, at: index) }
        else { playback.playTracks(tracks, at: index) }
    }

    private func rootLabel(_ id: String) -> String {
        guard roots.count != 1, let index = roots.firstIndex(of: id) else { return kind }
        return "\(kind) \(index + 1)"
    }

    private func load() async {
        loading = true
        defer { loading = false }
        var audio: [LibrarySong] = []
        var seen = Set<String>()
        var after: String?
        do {
            repeat {
                let page = try await session.client.listLibraryMusic(query: .init(
                    limit: 100, after: after, kind: spoken ? .spoken : .music
                )).ok.body.json
                for song in page.items where spoken == (song.track.bookId != nil) {
                    if seen.insert(song.track.id).inserted { audio.append(song) }
                }
                if let next = page.nextAfter, next.isEmpty || next == after { throw CocoaError(.coderReadCorrupt) }
                after = page.nextAfter
            } while after != nil
            songs = audio
            if !path.isEmpty, !songs.contains(where: AudioFolder(path).contains) { path = [] }
            failed = false
        } catch is CancellationError {
            return
        } catch {
            failed = true
        }
    }
}
