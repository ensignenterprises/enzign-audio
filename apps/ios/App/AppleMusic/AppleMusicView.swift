import MusicKit
import SwiftUI
import UIKit

/** Search the Apple Music catalog or browse the signed-in user’s library. */
struct AppleMusicView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if let music = app.appleMusic {
            AppleMusicPage(model: music)
        }
    }
}

private struct AppleMusicPage: View {
    let model: AppleMusicModel
    @State private var shelf: AppleMusicModel.Shelf = .playlists
    @State private var confirmDisconnect = false

    var body: some View {
        Group {
            if model.authorized {
                music
            } else {
                accessPanel
            }
        }
        .background(Theme.background)
        .navigationTitle("Apple Music")
        .navigationDestination(for: AppleMusicRoute.self) { route in
            AppleMusicDetail(model: model, route: route)
        }
        .task(id: model.authorized) { await model.load() }
        .toolbar {
            if model.authorized {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Disconnect") { confirmDisconnect = true }
                }
            }
        }
        .confirmationDialog("Disconnect Apple Music?", isPresented: $confirmDisconnect, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) {
                shelf = .playlists
                model.disconnect()
            }
        } message: {
            Text("This stops playback and clears Apple Music in Enzign Archive on this device. Your Apple account stays signed in. To revoke access, turn off Enzign Archive in Settings › Privacy & Security › Media & Apple Music.")
        }
    }

    private var accessPanel: some View {
        VStack(spacing: 18) {
            Spacer()
            Text("Apple Music").font(Theme.serif(34)).foregroundStyle(Theme.ivory)
            Text(model.accessProblem?.message ?? "Connect to search for songs on Apple Music and play your playlists and albums. Catalog playback requires a subscription.")
                .multilineTextAlignment(.center)
                .foregroundStyle(model.accessProblem == nil ? Theme.muted : Theme.error)
            if model.requesting {
                ProgressView().tint(Theme.ivory)
            } else if model.status == .notDetermined || model.status == .authorized {
                Button { model.requestAccess() } label: {
                    Text("Connect Apple Music").frame(minWidth: 220)
                }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.background)
            }
            if model.disconnected && model.status == .authorized {
                Text("Disconnected here. To revoke system access, turn off Enzign Archive in Settings › Privacy & Security › Media & Apple Music.")
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(Theme.muted)
            }
            if model.accessProblem == .denied || (model.disconnected && model.status == .authorized),
               let settings = URL(string: UIApplication.openSettingsURLString) {
                Button("Open Settings") { UIApplication.shared.open(settings) }
            }
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var music: some View {
        VStack(spacing: 0) {
            if model.term.isEmpty {
                Picker("Shelf", selection: $shelf) {
                    Text("Playlists").tag(AppleMusicModel.Shelf.playlists)
                    Text("Albums").tag(AppleMusicModel.Shelf.albums)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            List {
                if let problem = model.subscriptionProblem {
                    RetryRow(message: problem.message) { Task { await model.load(force: true) } }
                        .listRowBackground(Theme.background)
                }
                if model.term.isEmpty { libraryRows } else { catalogRows }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .refreshable { await model.load(force: true) }
            AppleMusicPlayerBar(playback: model.playback)
        }
        .searchable(
            text: Binding(get: { model.query }, set: { model.editQuery($0) }),
            placement: .navigationBarDrawer(displayMode: .always),
            prompt: "Search Apple Music songs"
        )
        .onSubmit(of: .search) { model.search() }
        .onDisappear { model.editQuery("") }
    }

    @ViewBuilder
    private var catalogRows: some View {
        switch model.catalog {
        case .idle:
            Button("Search Apple Music for “\(model.term)”") { model.search() }
                .listRowBackground(Theme.background)
        case .searching:
            progress
        case .failed(let problem):
            RetryRow(message: problem.message) { model.search() }
                .listRowBackground(Theme.background)
        case .results(let songs):
            if songs.isEmpty {
                message("No songs found on Apple Music.")
            } else {
                if model.canPlay == nil, model.subscriptionProblem == nil { message("Checking your subscription…") }
                ForEach(songs) { song in
                    Button { model.playCatalogSong(id: song.id) } label: {
                        AppleMusicLabel(
                            title: song.title,
                            subtitle: song.enqueue == nil ? "Unavailable · \(song.subtitle)" : song.subtitle,
                            artwork: song.artwork, explicit: song.explicit
                        )
                    }
                    .buttonStyle(.plain)
                    .disabled(song.enqueue == nil || model.canPlay != true)
                    .listRowBackground(Theme.background)
                }
            }
        }
    }

    @ViewBuilder
    private var libraryRows: some View {
        if let problem = model.libraryProblem, problem != model.subscriptionProblem {
            RetryRow(message: problem.message) { Task { await model.load(force: true) } }
                .listRowBackground(Theme.background)
        }
        switch shelf {
        case .playlists:
            ForEach(model.playlists) { playlist in
                NavigationLink(value: AppleMusicRoute.collection(.playlist(playlist))) {
                    AppleMusicLabel(
                        title: playlist.name, subtitle: attributed(playlist.curatorName), artwork: playlist.artwork, explicit: false
                    )
                }
                .listRowBackground(Theme.background)
                .onAppear { if playlist.id == model.playlists.last?.id { model.loadMore(.playlists) } }
            }
        case .albums:
            ForEach(model.albums) { album in
                NavigationLink(value: AppleMusicRoute.collection(.album(album))) {
                    AppleMusicLabel(
                        title: album.title, subtitle: attributed(album.artistName), artwork: album.artwork,
                        explicit: album.contentRating == .explicit
                    )
                }
                .listRowBackground(Theme.background)
                .onAppear { if album.id == model.albums.last?.id { model.loadMore(.albums) } }
            }
        }
        if model.loading {
            progress
        } else if model.libraryProblem == nil, shelf == .playlists ? model.playlists.isEmpty : model.albums.isEmpty {
            message("Nothing here yet. Search for a song in the Apple Music catalog above.")
        }
    }

    private var progress: some View {
        ProgressView().tint(Theme.ivory).frame(maxWidth: .infinity).padding(20).listRowBackground(Theme.background)
    }

    private func message(_ text: String) -> some View {
        Text(text).foregroundStyle(Theme.muted).listRowBackground(Theme.background)
    }

    private func attributed(_ name: String?) -> String {
        name.map { "\($0) · Apple Music" } ?? "Apple Music"
    }
}

/** A playlist, album or song in a list. */
struct AppleMusicLabel: View {
    let title: String
    let subtitle: String
    let artwork: Artwork?
    let explicit: Bool

    var body: some View {
        HStack(spacing: 14) {
            Group {
                if let artwork {
                    ArtworkImage(artwork, width: 52, height: 52)
                } else {
                    Theme.surfaceVariant
                }
            }
            .frame(width: 52, height: 52)
            .clipShape(RoundedRectangle(cornerRadius: 4))
            VStack(alignment: .leading, spacing: 3) {
                Text(title).foregroundStyle(Theme.ivory).lineLimit(2)
                HStack(spacing: 6) {
                    if explicit {
                        Text("E")
                            .font(.caption2.bold())
                            .foregroundStyle(Theme.background)
                            .padding(.horizontal, 4)
                            .background(Theme.muted, in: RoundedRectangle(cornerRadius: 2))
                            .accessibilityLabel("Explicit")
                    }
                    Text(subtitle)
                        .font(.caption)
                        .foregroundStyle(Theme.muted)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        // Without this, a tap on the empty space beside a short title does nothing.
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

/** Under the list, always in view: the tapped item starting, playing, or why it didn't. */
struct AppleMusicPlayerBar: View {
    let playback: AppleMusicPlayback

    var body: some View {
        switch playback.state {
        case .starting:
            HStack(spacing: 12) {
                Text("Starting \(playback.title)").foregroundStyle(Theme.ivory).lineLimit(1)
                Spacer()
                ProgressView().tint(Theme.ivory)
            }
            .appleMusicBar()
        case let .failed(failure):
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(playback.title).foregroundStyle(Theme.ivory).lineLimit(1)
                    Text(failure.message).font(.callout).foregroundStyle(Theme.error)
                    if let code = failure.code {
                        Text(code).font(.caption).foregroundStyle(Theme.muted).textSelection(.enabled)
                    }
                }
                Spacer()
                Button("Try again") { playback.retry() }
            }
            .appleMusicBar()
        case .idle, .started:
            // A new start replaces MusicKit's queue object, so watch the new one.
            AppleMusicNowPlaying(playback: playback).id(playback.attempt)
        }
    }
}

private extension View {
    func appleMusicBar() -> some View {
        padding(.horizontal, 20).padding(.vertical, 12).background(Theme.surface)
    }
}

/** What Apple Music is playing, with play and pause. */
private struct AppleMusicNowPlaying: View {
    let playback: AppleMusicPlayback
    @ObservedObject private var state = ApplicationMusicPlayer.shared.state
    @ObservedObject private var queue = ApplicationMusicPlayer.shared.queue

    init(playback: AppleMusicPlayback) {
        self.playback = playback
    }

    var body: some View {
        if let title = queue.currentEntry?.title ?? (playback.state == .started ? playback.title : nil) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(Theme.ivory).lineLimit(1)
                    Text(queue.currentEntry?.subtitle.map { "\($0) · Apple Music" } ?? "Apple Music")
                        .font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer()
                Button { playback.togglePlay() } label: {
                    Image(systemName: state.playbackStatus == .playing ? "pause.fill" : "play.fill")
                        .font(.title2)
                        .accessibilityLabel(state.playbackStatus == .playing ? "Pause" : "Play")
                }
            }
            .appleMusicBar()
        }
    }
}
