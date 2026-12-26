import MusicKit
import SwiftUI
import UIKit

/** The Apple Music page: access, then the user's library playlists and albums, each opening its songs. Empty when this build has no Apple Music. */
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

    var body: some View {
        Group {
            if model.authorized {
                library
            } else {
                accessPanel
            }
        }
        .background(Theme.background)
        .navigationTitle("Apple Music")
        .navigationDestination(for: AppleMusicRoute.self) { route in
            switch route {
            case let .collection(collection): AppleMusicCollectionView(model: model, collection: collection)
            case let .artist(name, songs): AppleMusicArtistView(model: model, name: name, songs: songs)
            }
        }
        .task { await model.load() }
    }

    private var accessPanel: some View {
        VStack(spacing: 18) {
            Spacer()
            Text("Apple Music").font(Theme.serif(34)).foregroundStyle(Theme.ivory)
            Text(model.problem?.message ?? "Allow access to see your Apple Music playlists and albums and play them here.")
                .multilineTextAlignment(.center)
                .foregroundStyle(model.problem == nil ? Theme.muted : Theme.error)
            if model.status == .notDetermined {
                Button { Task { await model.requestAccess() } } label: {
                    Text("Connect Apple Music").frame(minWidth: 220)
                }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.background)
            } else if model.status == .denied, let settings = URL(string: UIApplication.openSettingsURLString) {
                Button("Open Settings") { UIApplication.shared.open(settings) }
            }
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var library: some View {
        VStack(spacing: 0) {
            Picker("Shelf", selection: $shelf) {
                Text("Playlists").tag(AppleMusicModel.Shelf.playlists)
                Text("Albums").tag(AppleMusicModel.Shelf.albums)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            List {
                if let problem = model.problem {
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
                        .onAppear { if playlist.id == model.playlists.last?.id { Task { await model.loadMore(.playlists) } } }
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
                        .onAppear { if album.id == model.albums.last?.id { Task { await model.loadMore(.albums) } } }
                    }
                }
                if model.loading {
                    ProgressView().tint(Theme.ivory).frame(maxWidth: .infinity).padding(20).listRowBackground(Theme.background)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .refreshable { await model.load(force: true) }
            AppleMusicPlayerBar(playback: model.playback)
        }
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
