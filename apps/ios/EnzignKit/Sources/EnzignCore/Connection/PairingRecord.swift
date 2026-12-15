import EnzignAPI
import Foundation

public typealias LANConnection = Components.Schemas.LANConnection

/** The tailcat side of a pairing: the server's main address and this device's key. */
public struct RemoteConnection: Codable, Equatable, Sendable, CustomStringConvertible {
    public let address: String
    public let deviceKey: String

    public init(address: String, deviceKey: String) {
        self.address = address
        self.deviceKey = deviceKey
    }

    public var description: String { "RemoteConnection(<secret>)" }
}

/** A tailcat pairing the server's admin has not approved yet. */
public struct PendingApproval: Codable, Equatable, Sendable {
    public let fingerprint: String
    public let since: Date

    public init(fingerprint: String, since: Date) {
        self.fingerprint = fingerprint
        self.since = since
    }
}

/**
 * What a pairing saves. A home-only pairing has only [lan]. A tailcat pairing
 * has [remote] and, when the server advertises a home address, [lan] too.
 * [pending] is set while the server's admin has not approved the device.
 */
public struct PairingRecord: Equatable, Sendable, CustomStringConvertible {
    public let lan: LANConnection?
    public let remote: RemoteConnection?
    public let pending: PendingApproval?

    public init(lan: LANConnection? = nil, remote: RemoteConnection? = nil, pending: PendingApproval? = nil) throws {
        guard lan != nil || remote != nil else { throw InvalidPairing("pairing has no route") }
        guard pending == nil || remote != nil else { throw InvalidPairing("only tailcat pairings wait for approval") }
        if let lan {
            _ = try PinnedServer(address: lan.address, pin: lan.pin)
            _ = try decodeConnectionSecret(lan.credential)
        }
        self.lan = lan
        self.remote = remote
        self.pending = pending
    }

    public var approved: Bool { pending == nil }

    public func approving() -> PairingRecord {
        // Valid by construction: dropping pending keeps every other rule.
        try! PairingRecord(lan: lan, remote: remote, pending: nil)
    }

    /** A stable, non-secret name for this pairing's device-local data. */
    public var storageKey: String {
        let secret = lan?.credential ?? remote?.deviceKey ?? ""
        // FNV-1a keeps this free of crypto; the key only has to be stable and distinct.
        var hash: UInt64 = 0xCBF2_9CE4_8422_2325
        for byte in secret.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x0000_0100_0000_01B3
        }
        return String(hash, radix: 16)
    }

    public var description: String {
        "PairingRecord(lan=\(lan != nil), remote=\(remote != nil), approved=\(approved))"
    }
}

extension PairingRecord: Codable {
    private enum CodingKeys: String, CodingKey { case version, lan, remote, pending }
    private static let version = 1

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        guard try container.decode(Int.self, forKey: .version) == Self.version else {
            throw InvalidPairing("unsupported saved pairing")
        }
        try self.init(
            lan: container.decodeIfPresent(LANConnection.self, forKey: .lan),
            remote: container.decodeIfPresent(RemoteConnection.self, forKey: .remote),
            pending: container.decodeIfPresent(PendingApproval.self, forKey: .pending)
        )
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(Self.version, forKey: .version)
        try container.encodeIfPresent(lan, forKey: .lan)
        try container.encodeIfPresent(remote, forKey: .remote)
        try container.encodeIfPresent(pending, forKey: .pending)
    }

    public func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .millisecondsSince1970
        return try encoder.encode(self)
    }

    public static func decode(_ data: Data) throws -> PairingRecord {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .millisecondsSince1970
        return try decoder.decode(PairingRecord.self, from: data)
    }
}

/** Saves the pairing in the platform's secure storage. */
public protocol CredentialStore: Sendable {
    func read() throws -> PairingRecord?
    func write(_ record: PairingRecord) throws
    func clear() throws
}
