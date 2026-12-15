import MusicKit
import SwiftUI
import UIKit

/** The Apple Music page: access, then the user's library playlists and albums. Empty when this build has no Apple Music. */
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
                        AppleMusicRow(title: playlist.name, subtitle: playlist.curatorName, artwork: playlist.artwork, explicit: false) {
                            Task { await model.play(playlist) }
                        }
                        .onAppear { if playlist.id == model.playlists.last?.id { Task { await model.loadMore(.playlists) } } }
                    }
                case .albums:
                    ForEach(model.albums) { album in
                        AppleMusicRow(
                            title: album.title, subtitle: album.artistName, artwork: album.artwork,
                            explicit: album.contentRating == .explicit
                        ) {
                            Task { await model.play(album) }
                        }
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
            AppleMusicNowPlaying(model: model)
        }
    }
}

private struct AppleMusicRow: View {
    let title: String
    let subtitle: String?
    let artwork: Artwork?
    let explicit: Bool
    let play: () -> Void

    var body: some View {
        Button(action: play) {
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
                        Text(subtitle.map { "\($0) · Apple Music" } ?? "Apple Music")
                            .font(.caption)
                            .foregroundStyle(Theme.muted)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.vertical, 4)
        }
        .buttonStyle(.plain)
        .listRowBackground(Theme.background)
    }
}

/** What Apple Music is playing, with play and pause. */
private struct AppleMusicNowPlaying: View {
    let model: AppleMusicModel
    @ObservedObject private var state = ApplicationMusicPlayer.shared.state
    @ObservedObject private var queue = ApplicationMusicPlayer.shared.queue

    var body: some View {
        if let entry = queue.currentEntry {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(entry.title).foregroundStyle(Theme.ivory).lineLimit(1)
                    Text(entry.subtitle.map { "\($0) · Apple Music" } ?? "Apple Music")
                        .font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer()
                Button { Task { await model.togglePlay() } } label: {
                    Image(systemName: state.playbackStatus == .playing ? "pause.fill" : "play.fill")
                        .font(.title2)
                        .accessibilityLabel(state.playbackStatus == .playing ? "Pause" : "Play")
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(Theme.surface)
        }
    }
}
