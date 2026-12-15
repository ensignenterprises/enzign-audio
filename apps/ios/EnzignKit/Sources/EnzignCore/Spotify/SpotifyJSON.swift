import Foundation

/**
 * Decodes Web API pages leniently: a field Spotify leaves out or nulls drops only that
 * item or detail. Items whose URI isn't a Spotify URI of the expected kind are dropped,
 * and artwork is kept only from Spotify's HTTPS image hosts.
 */
enum SpotifyJSON {
    private struct Image: Decodable { let url: String? }
    private struct Artist: Decodable { let name: String? }
    private struct Links: Decodable { let spotify: String? }
    private struct Owner: Decodable { let display_name: String? }
    private struct Count: Decodable { let total: Int? }

    private struct Playlist: Decodable {
        let uri: String?
        let name: String?
        let owner: Owner?
        let images: [Image]?
        // Spotify renamed the playlist's track count field from `tracks` to `items` in 2026.
        let items: Count?
        let tracks: Count?
        let external_urls: Links?
    }

    private struct Album: Decodable {
        let uri: String?
        let name: String?
        let artists: [Artist]?
        let images: [Image]?
        let external_urls: Links?
    }

    private struct Track: Decodable {
        let uri: String?
        let name: String?
        let explicit: Bool?
        let artists: [Artist]?
        let album: Album?
        let external_urls: Links?
    }

    private struct SavedTrack: Decodable { let track: Track? }
    private struct SavedAlbum: Decodable { let album: Album? }
    private struct Lenient<T: Decodable>: Decodable {
        let value: T?
        init(from decoder: Decoder) throws { value = try? T(from: decoder) }
    }

    private struct Page<T: Decodable>: Decodable {
        let items: [Lenient<T>]
        let next: String?
    }

    static func page(_ data: Data, shelf: SpotifyShelf) -> SpotifyPage? {
        let decoder = JSONDecoder()
        switch shelf {
        case .playlists:
            guard let page = try? decoder.decode(Page<Playlist>.self, from: data) else { return nil }
            return SpotifyPage(items: page.items.compactMap { $0.value.flatMap(item) }, next: next(page.next))
        case .likedSongs:
            guard let page = try? decoder.decode(Page<SavedTrack>.self, from: data) else { return nil }
            return SpotifyPage(items: page.items.compactMap { $0.value?.track.flatMap(item) }, next: next(page.next))
        case .albums:
            guard let page = try? decoder.decode(Page<SavedAlbum>.self, from: data) else { return nil }
            return SpotifyPage(items: page.items.compactMap { $0.value?.album.flatMap(item) }, next: next(page.next))
        }
    }

    private static func item(_ playlist: Playlist) -> SpotifyItem? {
        let count = (playlist.items ?? playlist.tracks)?.total
        let parts = [playlist.owner?.display_name, count.map { $0 == 1 ? "1 song" : "\($0) songs" }].compactMap { $0 }
        return make(uri: playlist.uri, kind: "playlist", title: playlist.name, subtitle: parts.joined(separator: " · "),
                    images: playlist.images, explicit: false, link: playlist.external_urls)
    }

    private static func item(_ track: Track) -> SpotifyItem? {
        make(uri: track.uri, kind: "track", title: track.name, subtitle: names(track.artists),
             images: track.album?.images, explicit: track.explicit ?? false, link: track.external_urls)
    }

    private static func item(_ album: Album) -> SpotifyItem? {
        make(uri: album.uri, kind: "album", title: album.name, subtitle: names(album.artists),
             images: album.images, explicit: false, link: album.external_urls)
    }

    private static func names(_ artists: [Artist]?) -> String {
        (artists ?? []).compactMap(\.name).joined(separator: ", ")
    }

    private static func make(
        uri: String?, kind: String, title: String?, subtitle: String, images: [Image]?, explicit: Bool, link: Links?
    ) -> SpotifyItem? {
        guard let uri, let title, let id = spotifyId(uri, kind: kind) else { return nil }
        let web = link?.spotify.flatMap(URL.init(string:)).flatMap { isOpenSpotify($0) ? $0 : nil }
            ?? URL(string: "https://open.spotify.com/\(kind)/\(id)")!
        let artwork = (images ?? []).lazy.compactMap { $0.url.flatMap(URL.init(string:)) }.first(where: isArtwork)
        return SpotifyItem(uri: uri, title: title, subtitle: subtitle.isEmpty ? nil : subtitle, artwork: artwork,
                           explicit: explicit, webURL: web)
    }

    /** The base-62 ID of a `spotify:<kind>:<id>` URI, or nil for anything else. */
    static func spotifyId(_ uri: String, kind: String) -> String? {
        let parts = uri.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0] == "spotify", parts[1] == kind,
              !parts[2].isEmpty, parts[2].count <= 64,
              parts[2].allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) })
        else { return nil }
        return String(parts[2])
    }

    /** Artwork only from Spotify's image CDNs over HTTPS. */
    static func isArtwork(_ url: URL) -> Bool {
        guard url.scheme == "https", url.user == nil, url.port == nil, let host = url.host?.lowercased() else { return false }
        return host == "i.scdn.co" || host == "mosaic.scdn.co" || host.hasSuffix(".spotifycdn.com")
    }

    static func isOpenSpotify(_ url: URL) -> Bool {
        url.scheme == "https" && url.host == "open.spotify.com" && url.user == nil && url.port == nil
    }

    /** Only Web API URLs are followed as next pages. */
    static func isWebAPI(_ url: URL) -> Bool {
        url.scheme == "https" && url.host == "api.spotify.com" && url.user == nil && url.port == nil
            && url.path.hasPrefix("/v1/me/")
    }

    private static func next(_ raw: String?) -> URL? {
        raw.flatMap(URL.init(string:)).flatMap { isWebAPI($0) ? $0 : nil }
    }
}
