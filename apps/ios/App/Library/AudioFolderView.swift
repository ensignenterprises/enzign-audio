import EnzignAPI
import EnzignCore
import SwiftUI

struct AudioFolderView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    @State private var path: [String] = []
    @State private var search = ""
    let spoken: Bool
    var songsOnly = false

    private var list: SongList { spoken ? session.storyFiles : session.songs }
    private var songs: [LibrarySong] { list.songs }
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
            if !list.complete, !list.failed {
                ProgressView().listRowBackground(Theme.background)
            } else if list.failed {
                RetryRow(message: "Couldn’t load the folders.") { Task { await load(now: true) } }.listRowBackground(Theme.background)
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
        .task(id: session.changes) { await load() }
        .refreshable { await load(now: true) }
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

    private func load(now: Bool = false) async {
        await list.refresh(changes: session.changes, now: now)
        if list.complete, !path.isEmpty, !songs.contains(where: AudioFolder(path).contains) { path = [] }
    }
}
