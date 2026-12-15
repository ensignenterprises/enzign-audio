import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/** The tabs of the Spotify page, each one Web API list of the user's library. */
public enum SpotifyShelf: String, CaseIterable, Sendable {
    case playlists
    case likedSongs
    case albums

    var firstPage: URL {
        let path = switch self {
        case .playlists: "me/playlists"
        case .likedSongs: "me/tracks"
        case .albums: "me/albums"
        }
        return URL(string: "https://api.spotify.com/v1/\(path)?limit=50")!
    }
}

/** One playlist, song or album as Spotify names it, with what's needed to open it in Spotify. */
public struct SpotifyItem: Identifiable, Hashable, Sendable {
    public let uri: String
    public let title: String
    public let subtitle: String?
    public let artwork: URL?
    public let explicit: Bool
    /** The item on open.spotify.com, for phones without the Spotify app. */
    public let webURL: URL

    public var id: String { uri }
    public var appURL: URL? { URL(string: uri) }
}

/** A page of Spotify items and the next page's URL, if any. */
public struct SpotifyPage: Sendable {
    public let items: [SpotifyItem]
    public let next: URL?
}

/**
 * Reads the user's playlists, liked songs and albums from the Web API. Nothing is stored:
 * every page is fetched when shown. A 401 refreshes the token once and retries.
 */
public struct SpotifyLibrary: Sendable {
    private let auth: SpotifyAuth
    private let http: SpotifyHTTP

    public init(auth: SpotifyAuth, http: SpotifyHTTP) {
        self.auth = auth
        self.http = http
    }

    /** The first page of [shelf], or the page at [next] from the previous one. */
    public func page(_ shelf: SpotifyShelf, next: URL? = nil) async throws -> SpotifyPage {
        let url = next ?? shelf.firstPage
        guard SpotifyJSON.isWebAPI(url) else { throw SpotifyProblem.rejected }
        var token = try await auth.accessToken()
        var (data, status) = try await get(url, token: token)
        if status == 401 {
            token = try await auth.accessToken(rejected: token)
            (data, status) = try await get(url, token: token)
        }
        guard status == 200 else { throw SpotifyProblem.forWebStatus(status) }
        guard let page = SpotifyJSON.page(data, shelf: shelf) else { throw SpotifyProblem.rejected }
        return page
    }

    private func get(_ url: URL, token: String) async throws -> (Data, Int) {
        var request = URLRequest(url: url, timeoutInterval: 30)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        do { return try await http.send(request) } catch { throw SpotifyProblem.network }
    }
}
