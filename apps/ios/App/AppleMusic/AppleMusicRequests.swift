import MusicKit

/** Only MusicKit ever handles the audio. An unavailable result has no queue action. */
struct AppleMusicCatalogSong: Identifiable {
    let id: String
    let title: String
    let subtitle: String
    let artwork: Artwork?
    let explicit: Bool
    let enqueue: (@MainActor () -> Void)?
}

/** Keep system authorization, account and catalog calls out of synthetic tests. */
@MainActor
struct AppleMusicRequests {
    var status: @MainActor () -> MusicAuthorization.Status
    var authorize: @MainActor () async -> MusicAuthorization.Status
    var canPlay: @MainActor () async throws -> Bool
    var playlists: @MainActor () async throws -> MusicItemCollection<MusicKit.Playlist>
    var albums: @MainActor () async throws -> MusicItemCollection<MusicKit.Album>
    var search: @MainActor (String) async throws -> [AppleMusicCatalogSong]

    var observeSubscription: (@MainActor (@escaping @MainActor (Bool) -> Void) async -> Void)? = nil

    static let musicKit = AppleMusicRequests(
        status: { MusicAuthorization.currentStatus },
        authorize: { await MusicAuthorization.request() },
        canPlay: { try await MusicSubscription.current.canPlayCatalogContent },
        playlists: {
            var request = MusicLibraryRequest<MusicKit.Playlist>()
            request.limit = 50
            return try await request.response().items
        },
        albums: {
            var request = MusicLibraryRequest<MusicKit.Album>()
            request.limit = 50
            return try await request.response().items
        },
        search: { term in
            var request = MusicCatalogSearchRequest(term: term, types: [MusicKit.Song.self])
            request.limit = 25
            let response = try await request.response()
            return response.songs.map { song in
                let enqueue: @MainActor () -> Void = {
                    ApplicationMusicPlayer.shared.queue = ApplicationMusicPlayer.Queue(for: [song])
                }
                return AppleMusicCatalogSong(
                    id: song.id.rawValue,
                    title: song.title,
                    subtitle: [song.artistName, song.albumTitle ?? ""].filter { !$0.isEmpty }.joined(separator: " · "),
                    artwork: song.artwork,
                    explicit: song.contentRating == .explicit,
                    enqueue: song.playParameters == nil ? nil : enqueue
                )
            }
        },
        observeSubscription: { update in
            for await subscription in MusicSubscription.subscriptionUpdates {
                guard !Task.isCancelled else { return }
                update(subscription.canPlayCatalogContent)
            }
        }
    )
}
