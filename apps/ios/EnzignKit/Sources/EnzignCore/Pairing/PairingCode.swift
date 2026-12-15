import Foundation

/** A scanned or pasted enzign-audio://pair link. */
public enum PairingCode: Equatable, Sendable {
    /** A home-only code: the pinned home server, the pairing ID and its code. */
    case home(server: PinnedServer, id: String, code: String)
    /** A tailcat invite: the pairing-only address and its single-use code. */
    case remote(address: String, code: String)

    public var code: String {
        switch self {
        case let .home(_, _, code), let .remote(_, code): code
        }
    }

    private static let maxLinkLength = 4096

    /**
     * Parses a pairing link. An HTTPS address is a home-only code with a TLS
     * pin; any other address is a tailcat invite (ADR 0015).
     */
    public static func parse(_ text: String) throws -> PairingCode {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count <= maxLinkLength,
              let link = URLComponents(string: trimmed),
              link.scheme == "enzign-audio", link.percentEncodedHost == "pair",
              link.user == nil, link.password == nil, link.port == nil,
              link.percentEncodedPath.isEmpty, link.fragment == nil,
              let query = link.percentEncodedQuery
        else { throw InvalidPairing("not a pairing link") }

        var fields: [String: String] = [:]
        let known: Set = ["addr", "pin", "id", "code"]
        for entry in query.split(separator: "&", omittingEmptySubsequences: false) {
            let pair = entry.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            let key = try decode(pair[0])
            guard known.contains(key) else { continue }
            let value = pair.count > 1 ? try decode(pair[1]) : ""
            guard !value.trimmingCharacters(in: .whitespaces).isEmpty, fields[key] == nil else {
                throw InvalidPairing("pairing link field \(key)")
            }
            fields[key] = value
        }

        func field(_ name: String) throws -> String {
            guard let value = fields[name] else { throw InvalidPairing("pairing link has no \(name)") }
            return value
        }
        let address = try field("addr")
        if address.hasPrefix("https://") {
            return try .home(server: PinnedServer(address: address, pin: field("pin")), id: field("id"), code: field("code"))
        }
        guard !address.contains(":"), !address.contains("/") else { throw InvalidPairing("tailcat address") }
        return .remote(address: address, code: try field("code"))
    }

    /** Form decoding, as the server encodes the link's query. */
    private static func decode(_ value: Substring) throws -> String {
        guard let decoded = value.replacingOccurrences(of: "+", with: " ").removingPercentEncoding else {
            throw InvalidPairing("pairing link encoding")
        }
        return decoded
    }
}
