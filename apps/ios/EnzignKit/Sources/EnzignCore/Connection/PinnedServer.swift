import Foundation

/** Thrown when a pairing link, saved pairing or server answer is malformed. */
public struct InvalidPairing: Error, Equatable {
    public let reason: String

    public init(_ reason: String) {
        self.reason = reason
    }
}

/**
 * A home server reached over HTTPS at a LAN IP address and trusted only by
 * its TLS pin: the SHA-256 of its leaf certificate's SubjectPublicKeyInfo.
 */
public struct PinnedServer: Sendable, Equatable {
    /** The origin without a trailing slash, as https://host:port. */
    public let origin: URL
    public let host: String
    public let port: Int
    public let pin: String
    public let pinDigest: [UInt8]

    public init(address: String, pin: String) throws {
        guard let parts = URLComponents(string: address),
              parts.scheme == "https",
              let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil,
              parts.path.isEmpty || parts.path == "/",
              parts.query == nil, parts.fragment == nil
        else { throw InvalidPairing("home address") }
        // URLComponents keeps the brackets of an IPv6 host.
        let bare = host.hasPrefix("[") && host.hasSuffix("]") ? String(host.dropFirst().dropLast()) : host
        guard bare.contains(":") || isIPv4(bare) else { throw InvalidPairing("home address is not an IP address") }
        self.host = bare
        port = parts.port ?? 443
        guard (1...65535).contains(port) else { throw InvalidPairing("home port") }
        let hostPart = bare.contains(":") ? "[\(bare)]" : bare
        guard let origin = URL(string: "https://\(hostPart):\(port)") else { throw InvalidPairing("home address") }
        self.origin = origin
        self.pin = pin
        pinDigest = try decodeConnectionSecret(pin)
    }

    /** The API base URL, ending in /api/v1. */
    public var apiBase: URL { origin.appendingPathComponent("api/v1") }

    public func sameOrigin(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme == "https" && parts.user == nil && parts.password == nil
            && normalizedHost(parts.host) == host && (parts.port ?? 443) == port
    }

    public static func == (lhs: PinnedServer, rhs: PinnedServer) -> Bool {
        lhs.host == rhs.host && lhs.port == rhs.port && lhs.pinDigest == rhs.pinDigest
    }
}

/** Decodes an unpadded, canonical base64url 32-byte secret, such as a pin or credential. */
public func decodeConnectionSecret(_ value: String) throws -> [UInt8] {
    let allowed = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
    guard value.count == 43, value.allSatisfy(allowed.contains) else { throw InvalidPairing("connection secret") }
    let standard = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/") + "="
    guard let data = Data(base64Encoded: standard), data.count == 32 else { throw InvalidPairing("connection secret") }
    // 43 characters carry 258 bits; the last two must be zero for a canonical encoding.
    guard encodeBase64URL(data) == value else { throw InvalidPairing("connection secret") }
    return [UInt8](data)
}

/** Unpadded base64url, as the server encodes secrets. */
public func encodeBase64URL(_ data: Data) -> String {
    data.base64EncodedString()
        .replacingOccurrences(of: "+", with: "-")
        .replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "=", with: "")
}

func normalizedHost(_ host: String?) -> String? {
    guard let host else { return nil }
    return host.hasPrefix("[") && host.hasSuffix("]") ? String(host.dropFirst().dropLast()) : host
}

func isIPv4(_ host: String) -> Bool {
    let parts = host.split(separator: ".", omittingEmptySubsequences: false)
    return parts.count == 4 && parts.allSatisfy { part in
        guard let value = Int(part), (0...255).contains(value) else { return false }
        return String(value) == part
    }
}
