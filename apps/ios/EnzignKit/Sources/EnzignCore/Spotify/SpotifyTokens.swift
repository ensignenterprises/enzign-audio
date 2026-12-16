import Foundation

/**
 * A Spotify sign-in: the access token, the refresh token and when the access token
 * expires. Kept only in this device's Keychain. Printing, dumping or interpolating it
 * never shows the tokens.
 */
public struct SpotifyTokens: Codable, Equatable, Sendable, CustomStringConvertible, CustomDebugStringConvertible,
    CustomReflectable {
    public let accessToken: String
    public let refreshToken: String
    public let expiresAt: Date

    public init(accessToken: String, refreshToken: String, expiresAt: Date) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.expiresAt = expiresAt
    }

    public var description: String { "SpotifyTokens(expiresAt: \(expiresAt))" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["expiresAt": expiresAt]) }

    /** Whether the access token should be refreshed first: within a minute of expiry. */
    public func needsRefresh(at now: Date) -> Bool {
        now.addingTimeInterval(60) >= expiresAt
    }

    /**
     * Reads Spotify's token response. A refresh may omit the refresh token, in which case
     * [previousRefresh] is kept; a rotated one replaces it.
     */
    static func parse(_ data: Data, now: Date, previousRefresh: String?) -> SpotifyTokens? {
        struct Response: Decodable {
            let access_token: String?
            let token_type: String?
            let expires_in: Int?
            let refresh_token: String?
        }
        guard let body = try? JSONDecoder().decode(Response.self, from: data),
              let access = body.access_token, !access.isEmpty,
              body.token_type?.lowercased() == "bearer",
              let expiresIn = body.expires_in, expiresIn > 0,
              let refresh = body.refresh_token.flatMap({ $0.isEmpty ? nil : $0 }) ?? previousRefresh
        else { return nil }
        return SpotifyTokens(accessToken: access, refreshToken: refresh, expiresAt: now.addingTimeInterval(TimeInterval(expiresIn)))
    }

    public func encoded() throws -> Data {
        try JSONEncoder().encode(self)
    }

    public static func decode(_ data: Data) throws -> SpotifyTokens {
        try JSONDecoder().decode(SpotifyTokens.self, from: data)
    }
}

/** Why a Spotify request or sign-in didn't work, in terms the UI explains. */
public enum SpotifyProblem: Error, Equatable, Sendable {
    /** The user said no, or Spotify doesn't let this account in. */
    case denied
    /** Spotify couldn't be reached. */
    case network
    /** Spotify answered in a way we couldn't use. */
    case rejected
    /** Spotify ended the sign-in; the user must sign in again. */
    case expired
    /** 403: in development mode, the account isn't on the app's tester list. */
    case notAllowed
    /** 429: too many requests, or the developer quota ran out. */
    case busy
    /** Nobody is signed in. */
    case signedOut
    /** The Keychain couldn't read, save or delete the sign-in. */
    case storage

    /** The problem for an HTTP [status] from the Web API. */
    static func forWebStatus(_ status: Int) -> SpotifyProblem {
        switch status {
        case 401: .expired
        case 403: .notAllowed
        case 429: .busy
        default: .rejected
        }
    }
}
