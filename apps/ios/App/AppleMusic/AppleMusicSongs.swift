import MusicKit

/** One of the user's playlists or albums, opened to see its songs. */
enum AppleMusicCollection: Hashable {
    case playlist(MusicKit.Playlist)
    case album(MusicKit.Album)

    var title: String {
        switch self {
        case let .playlist(playlist): playlist.name
        case let .album(album): album.title
        }
    }

    /** Every song in it, in its order, from the user's library. */
    func songs() async throws -> [AppleMusicSong] {
        var batch: MusicItemCollection<MusicKit.Track>?
        switch self {
        case let .playlist(playlist): batch = try await playlist.with([.tracks], preferredSource: .library).tracks
        case let .album(album): batch = try await album.with([.tracks], preferredSource: .library).tracks
        }
        var tracks: [MusicKit.Track] = []
        while let current = batch, !current.isEmpty {
            try Task.checkCancellation()
            tracks += Array(current)
            batch = current.hasNextBatch ? try await current.nextBatch() : nil
        }
        return tracks.enumerated().map { AppleMusicSong(position: $0.offset, track: $0.element) }
    }
}

/** A song at its place in a playlist, which can hold the same song twice. */
struct AppleMusicSong: Hashable, Identifiable {
    let position: Int
    let track: MusicKit.Track

    var id: Int { position }

    func matches(_ term: String) -> Bool {
        [track.title, track.artistName, track.albumTitle ?? ""].contains { $0.localizedStandardContains(term) }
    }
}

extension AppleMusicModel {
    func play(_ collection: AppleMusicCollection) {
        switch collection {
        case let .playlist(playlist): play(playlist)
        case let .album(album): play(album)
        }
    }

    /**
     * Plays [song] and then what follows it in [songs]. The queue starts at the song instead of
     * pointing into the whole list, because MusicKit can start such a list at the wrong place.
     * Songs Apple no longer offers are left out, so they can't stop the others.
     */
    func play(_ songs: [AppleMusicSong], from song: AppleMusicSong) {
        guard checkAccess() else { return }
        let queue = songs.drop { $0 != song }.filter { $0 == song || $0.track.playParameters != nil }.map(\.track)
        playback.start(song.track.title) { ApplicationMusicPlayer.shared.queue = ApplicationMusicPlayer.Queue(for: queue) }
    }
}
