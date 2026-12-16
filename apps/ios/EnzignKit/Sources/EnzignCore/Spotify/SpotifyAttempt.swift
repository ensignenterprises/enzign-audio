import Foundation

/**
 * The random parts of one PKCE sign-in attempt (RFC 7636): the code verifier and the
 * state that ties the redirect to this attempt. The app hashes the verifier with
 * SHA-256 for the challenge, since CryptoKit isn't available to this package on Linux.
 */
public struct SpotifyAttempt: Sendable {
    public let verifier: String
    public let state: String

    public init(verifier: String, state: String) {
        self.verifier = verifier
        self.state = state
    }

    /** A fresh attempt from the system's secure random generator. */
    public static func random() -> SpotifyAttempt {
        var generator = SystemRandomNumberGenerator()
        return SpotifyAttempt(verifier: randomText(64, using: &generator), state: randomText(32, using: &generator))
    }

    private static let alphabet = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    static func randomText(_ length: Int, using generator: inout some RandomNumberGenerator) -> String {
        String((0..<length).map { _ in alphabet.randomElement(using: &generator)! })
    }

    /** Base64url without padding, as the S256 challenge needs. */
    public static func base64url(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
