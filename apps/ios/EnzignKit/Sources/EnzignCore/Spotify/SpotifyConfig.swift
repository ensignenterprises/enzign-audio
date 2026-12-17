import Foundation

/**
 * The publisher's Spotify app (ADR 0017): its public client ID, set at build time.
 * Sign-in uses PKCE, so there is no client secret anywhere. A build without a valid
 * ID has no config, and the app hides Spotify.
 */
public struct SpotifyConfig: Equatable, Sendable {
    /** The one redirect URI registered in the Spotify dashboard, shared with Android. */
    public static let redirectURI = "com.ensignenterprises.audio://spotify/callback"
    public static let callbackScheme = "com.ensignenterprises.audio"
    static let callbackHost = "spotify"
    static let callbackPath = "/callback"

    /**
     * The fewest Web API scopes the library page needs: the user's playlists (private
     * and collaborative ones are hidden without the first two) and saved songs and albums.
     */
    public static let scopes = ["playlist-read-private", "playlist-read-collaborative", "user-library-read", "app-remote-control"]

    public let clientId: String

    /** The config for [raw], or nil unless it is a 32-character lowercase hex client ID. */
    public static func parse(_ raw: String?) -> SpotifyConfig? {
        guard let id = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              id.count == 32,
              id.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) })
        else { return nil }
        return SpotifyConfig(clientId: id)
    }

    /** Spotify's sign-in page for one attempt, bound to its [state] and PKCE [challenge]. */
    public func authorizeURL(state: String, challenge: String) -> URL {
        var parts = URLComponents(string: "https://accounts.spotify.com/authorize")!
        parts.queryItems = [
            URLQueryItem(name: "client_id", value: clientId),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "redirect_uri", value: Self.redirectURI),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "scope", value: Self.scopes.joined(separator: " ")),
        ]
        // URLComponents leaves "+" alone in queries; Spotify would read it as a space.
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return parts.url!
    }

    public static let tokenURL = URL(string: "https://accounts.spotify.com/api/token")!

    /** The form that redeems an authorization [code] with its PKCE [verifier]. */
    public func exchangeForm(code: String, verifier: String) -> Data {
        FormBody.encode([
            ("grant_type", "authorization_code"),
            ("code", code),
            ("redirect_uri", Self.redirectURI),
            ("client_id", clientId),
            ("code_verifier", verifier),
        ])
    }

    /** The form that trades a refresh token for a new access token. */
    public func refreshForm(refreshToken: String) -> Data {
        FormBody.encode([
            ("grant_type", "refresh_token"),
            ("refresh_token", refreshToken),
            ("client_id", clientId),
        ])
    }
}

/** application/x-www-form-urlencoded, escaping everything outside RFC 3986's unreserved set. */
enum FormBody {
    private static let unreserved = CharacterSet(charactersIn:
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    static func encode(_ fields: [(String, String)]) -> Data {
        let text = fields.map { name, value in
            "\(escape(name))=\(escape(value))"
        }.joined(separator: "&")
        return Data(text.utf8)
    }

    static func escape(_ text: String) -> String {
        text.addingPercentEncoding(withAllowedCharacters: unreserved) ?? ""
    }
}

/** What came back to the redirect URI for one sign-in attempt. */
public enum SpotifyCallback: Equatable, Sendable {
    case code(String)
    /** The user said no, or Spotify refused this account (for example, not on the tester list). */
    case denied
    /** Not our redirect, a different attempt's, or malformed: ignored. */
    case invalid

    /**
     * Reads [url] for the attempt with [expectedState]. Only the exact redirect URI with
     * exactly one matching state and exactly one code or error counts.
     */
    public static func parse(_ url: URL?, expectedState: String) -> SpotifyCallback {
        guard let url,
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme == SpotifyConfig.callbackScheme,
              parts.host == SpotifyConfig.callbackHost,
              parts.path == SpotifyConfig.callbackPath,
              parts.user == nil, parts.password == nil, parts.port == nil, parts.fragment == nil,
              !expectedState.isEmpty
        else { return .invalid }
        let items = parts.queryItems ?? []
        func single(_ name: String) -> String?? {
            let values = items.filter { $0.name == name }
            if values.isEmpty { return .some(nil) }
            guard values.count == 1 else { return nil }
            return .some(values[0].value)
        }
        guard let state = single("state"), state == expectedState,
              let code = single("code"), let error = single("error")
        else { return .invalid }
        switch (code, error) {
        case let (code?, nil) where !code.isEmpty: return .code(code)
        case (nil, _?): return .denied
        default: return .invalid
        }
    }
}
