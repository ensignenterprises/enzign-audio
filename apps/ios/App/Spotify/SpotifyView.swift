import EnzignCore
import SwiftUI
import UIKit

/** The Spotify page: sign-in, or the user's playlists, liked songs and albums. Empty when this build has no Spotify. */
struct SpotifyView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if let spotify = app.spotify {
            SpotifyPage(model: spotify)
        }
    }
}

private struct SpotifyPage: View {
    let model: SpotifyModel
    @State private var shelf: SpotifyShelf = .playlists
    @State private var confirmSignOut = false

    var body: some View {
        Group {
            switch model.account {
            case .restoring:
                ProgressView().tint(Theme.ivory).frame(maxWidth: .infinity, maxHeight: .infinity)
            case .signedOut, .signingIn:
                signInPanel
            case .signedIn:
                library
            }
        }
        .background(Theme.background)
        .navigationTitle("Spotify")
        .task { await model.restore() }
        .toolbar {
            if model.account == .signedIn {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Sign out") { confirmSignOut = true }
                }
            }
        }
        .confirmationDialog("Sign out of Spotify?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Sign out", role: .destructive) { Task { await model.signOut() } }
        } message: {
            Text("This device forgets your Spotify sign-in. To remove Enzign Archive’s access completely, go to spotify.com/account/apps.")
        }
    }

    private var signInPanel: some View {
        VStack(spacing: 18) {
            Spacer()
            Text("Spotify").font(Theme.serif(34)).foregroundStyle(Theme.ivory)
            Text(model.problem?.message ?? "Sign in to see your Spotify playlists, liked songs and albums. Direct playback needs Premium and the Spotify app. Otherwise, items open in Spotify.")
                .multilineTextAlignment(.center)
                .foregroundStyle(model.problem == nil ? Theme.muted : Theme.error)
            if model.account == .signingIn {
                ProgressView().tint(Theme.ivory)
            } else {
                Button { Task { await model.signIn() } } label: {
                    Text("Sign in to Spotify").frame(minWidth: 220)
                }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.background)
            }
            Text("Your Spotify sign-in stays on this device. It never reaches your server.")
                .font(.footnote)
                .multilineTextAlignment(.center)
                .foregroundStyle(Theme.muted)
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var library: some View {
        VStack(spacing: 0) {
            Picker("Shelf", selection: $shelf) {
                Text("Playlists").tag(SpotifyShelf.playlists)
                Text("Liked songs").tag(SpotifyShelf.likedSongs)
                Text("Albums").tag(SpotifyShelf.albums)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            if let current = model.shelves[shelf] {
                SpotifyShelfList(model: current).id(shelf)
            }
        }
    }
}

private struct SpotifyShelfList: View {
    let model: SpotifyShelfModel

    var body: some View {
        List {
            ForEach(model.items) { item in
                SpotifyRow(item: item)
                    .listRowBackground(Theme.background)
                    .onAppear {
                        if item.id == model.items.last?.id { Task { await model.loadMore() } }
                    }
            }
            Group {
                if model.loading {
                    ProgressView().tint(Theme.ivory).frame(maxWidth: .infinity).padding(20)
                } else if let problem = model.problem {
                    RetryRow(message: problem.message) { Task { await model.retry() } }
                } else if model.finished {
                    if model.items.isEmpty {
                        Text("Nothing here yet.").foregroundStyle(Theme.muted).frame(maxWidth: .infinity)
                    }
                    SpotifyAppButton()
                }
            }
            .listRowBackground(Theme.background)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .task { if model.items.isEmpty { await model.loadMore() } }
    }
}

/** A playlist, song or album with Spotify's own title and uncropped artwork. Tapping opens it in Spotify. */
private struct SpotifyRow: View {
    @Environment(AppModel.self) private var app
    let item: SpotifyItem

    var body: some View {
        Button { app.spotify?.remote.play(item) } label: {
            HStack(spacing: 14) {
                SpotifyArtwork(url: item.artwork)
                    .frame(width: 52, height: 52)
                .clipShape(RoundedRectangle(cornerRadius: 4))
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.title).foregroundStyle(Theme.ivory).lineLimit(2)
                    HStack(spacing: 6) {
                        if item.explicit {
                            Text("E")
                                .font(.caption2.bold())
                                .foregroundStyle(Theme.background)
                                .padding(.horizontal, 4)
                                .background(Theme.muted, in: RoundedRectangle(cornerRadius: 2))
                                .accessibilityLabel("Explicit")
                        }
                        Text(item.subtitle.map { "\($0) · Spotify" } ?? "Spotify")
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
        .buttonStyle(.plain)
    }
}

/** Spotify's own call to action at the end of each list: open the app, or get it. */
private struct SpotifyAppButton: View {
    var body: some View {
        let installed = SpotifyLinks.appInstalled
        Button(installed ? "OPEN SPOTIFY" : "GET SPOTIFY FREE") {
            UIApplication.shared.open(installed ? SpotifyLinks.app : SpotifyLinks.appStore)
        }
        .buttonStyle(.bordered)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
    }
}

/** Opens Spotify items in the Spotify app when it's installed, otherwise on open.spotify.com. */
@MainActor
enum SpotifyLinks {
    static let app = URL(string: "spotify:")!
    static let appStore = URL(string: "https://apps.apple.com/app/id324684580")!

    /** Needs `spotify` in LSApplicationQueriesSchemes. */
    static var appInstalled: Bool { UIApplication.shared.canOpenURL(app) }

    static func open(_ item: SpotifyItem) {
        if appInstalled, let url = item.appURL {
            UIApplication.shared.open(url)
        } else {
            UIApplication.shared.open(item.webURL)
        }
    }
}

/**
 * Spotify artwork, fetched with no cache and no redirects: playlist covers can identify a
 * private library, so they never land in the app's disk cache.
 */
private struct SpotifyArtwork: View {
    let url: URL?
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fit)
            } else {
                Theme.surfaceVariant
            }
        }
        .task(id: url) {
            image = nil
            guard let url, let answer = try? await SpotifyURLSession.artwork.send(URLRequest(url: url)), answer.1 == 200 else {
                return
            }
            image = UIImage(data: answer.0)
        }
    }
}
