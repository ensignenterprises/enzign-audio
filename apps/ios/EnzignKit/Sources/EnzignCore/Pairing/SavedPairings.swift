import EnzignAPI
import Foundation

public struct SavedPairing: Codable, Equatable, Identifiable, Sendable {
    public let id: UUID
    public let serverLabel: String
    public internal(set) var displayName: String?
    public internal(set) var role: Components.Schemas.ProfileRole?
    /** Set for the library inside this app, which has no saved credential. */
    var local: Bool?

    public var onDevice: Bool { local == true }

    static func thisDevice() -> SavedPairing {
        SavedPairing(id: UUID(), serverLabel: "On this device", local: true)
    }
}

/** One device-only Keychain item per ID. A nil ID refers to the old single item. */
public protocol CredentialStore: Sendable {
    func read(id: UUID?) throws -> PairingRecord?
    func write(_ record: PairingRecord, id: UUID?) throws
    func clear(id: UUID?) throws
}

struct PairingIndex: Codable {
    var entries: [SavedPairing] = []
    var activeID: UUID?
}

/** Credentials live in separate secure items. Only picker metadata goes in the index. */
@MainActor
struct SavedPairings {
    let credentials: CredentialStore
    let settings: KeyValueStore

    private let indexKey = "saved-pairings"
    // Retrying an interrupted migration replaces the same item on this device.
    static let migratedID = UUID(uuid: (0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))

    func load() throws -> PairingIndex {
        if let data = settings.data(forKey: indexKey) {
            let index = try JSONDecoder().decode(PairingIndex.self, from: data)
            // A completed migration must never restore the legacy record again.
            try? credentials.clear(id: nil)
            return index
        }
        guard let legacy = try credentials.read(id: nil) else { return PairingIndex() }
        let saved = entry(for: legacy, among: [], id: Self.migratedID)
        try credentials.write(legacy, id: saved.id)
        for prefix in ["positions-", "setup-dismissed-"] {
            if let data = settings.data(forKey: prefix + legacy.legacyStorageKey) {
                settings.set(data, forKey: prefix + saved.id.uuidString)
            }
        }
        let index = PairingIndex(entries: [saved], activeID: saved.id)
        try save(index)
        // Keep the legacy item until a later launch reads the index back: defaults
        // flush lazily, while a Keychain delete is immediate.
        return index
    }

    func discardUnreadableLegacy() throws {
        guard settings.data(forKey: indexKey) == nil else { throw PairingFailure.storage }
        try credentials.clear(id: nil)
    }

    func save(_ index: PairingIndex) throws {
        settings.set(try JSONEncoder().encode(index), forKey: indexKey)
    }

    func entry(for record: PairingRecord, among entries: [SavedPairing], id: UUID = UUID()) -> SavedPairing {
        for entry in entries {
            if let existing = try? credentials.read(id: entry.id),
               (record.lan != nil && record.lan?.pin == existing.lan?.pin)
                || (record.remote != nil && record.remote?.address == existing.remote?.address) {
                return SavedPairing(id: id, serverLabel: entry.serverLabel)
            }
        }
        // The API names the product, so distinguish installations by their LAN endpoint
        // when available. Tailcat addresses can contain secrets and stay in the Keychain.
        let endpoint = record.lan.flatMap { URLComponents(string: $0.address) }.flatMap { address in
            address.host.map { host in address.port.map { "\(host):\($0)" } ?? host }
        }
        let base = endpoint ?? "Server"
        var label = base
        var suffix = 2
        while entries.contains(where: { $0.serverLabel == label }) {
            label = "\(base) \(suffix)"
            suffix += 1
        }
        return SavedPairing(id: id, serverLabel: label)
    }
}
