import CryptoKit
import EnzignCore
import Foundation
import Security

/**
 * Keeps the Spotify sign-in in the Keychain on this device only: never synced to
 * iCloud or restored to another device, readable after the first unlock.
 */
struct KeychainSpotifyStore: SpotifyTokenStore {
    struct KeychainError: Error {
        let status: OSStatus
    }

    private var query: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.ensignenterprises.audio.spotify",
            kSecAttrAccount as String: "sign-in",
            kSecAttrSynchronizable as String: false,
        ]
    }

    func read() throws -> SpotifyTokens? {
        var lookup = query
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else { throw KeychainError(status: status) }
        return try SpotifyTokens.decode(data)
    }

    func write(_ tokens: SpotifyTokens) throws {
        let update: [String: Any] = [
            kSecValueData as String: try tokens.encoded(),
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        var status = SecItemUpdate(query as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            add.merge(update) { $1 }
            status = SecItemAdd(add as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }

    func clear() throws {
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status: status) }
    }
}

/**
 * Talks to Spotify's endpoints directly: no cookies, no cache on disk, and no redirects
 * followed, so a bearer token is never sent anywhere but the URL it was meant for.
 */
struct SpotifyURLSession: SpotifyHTTP {
    private final class NoRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(
            _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void
        ) {
            completionHandler(nil)
        }
    }

    private let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
    }()

    /** One session for artwork, so rows don't each make their own. */
    static let artwork = SpotifyURLSession()

    func send(_ request: URLRequest) async throws -> (Data, Int) {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        return (data, http.statusCode)
    }
}

/** The S256 code challenge for a PKCE [verifier] (RFC 7636 section 4.2). */
enum SpotifyPkce {
    static func challenge(_ verifier: String) -> String {
        SpotifyAttempt.base64url(Data(SHA256.hash(data: Data(verifier.utf8))))
    }
}
