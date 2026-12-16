import EnzignCore
import Foundation
import Security

/**
 * Keeps each pairing, including its bearer credential and device key, in the
 * Keychain on this device only: never synced to iCloud or restored to
 * another device, and readable after the first unlock so playback can
 * reconnect in the background.
 */
struct KeychainCredentialStore: CredentialStore {
    struct KeychainError: Error {
        let status: OSStatus
    }

    private let service = "com.ensignenterprises.audio.pairing"
    private func query(id: UUID?) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: id?.uuidString ?? "paired-server",
            kSecAttrSynchronizable as String: false,
        ]
    }

    func read(id: UUID?) throws -> PairingRecord? {
        var lookup = query(id: id)
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else { throw KeychainError(status: status) }
        return try PairingRecord.decode(data)
    }

    func write(_ record: PairingRecord, id: UUID?) throws {
        let query = query(id: id)
        let data = try record.encoded()
        let update: [String: Any] = [
            kSecValueData as String: data,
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

    func clear(id: UUID?) throws {
        let status = SecItemDelete(query(id: id) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status: status) }
    }
}

/** UserDefaults as the core's key-value store, for positions and small settings. */
final class DefaultsStore: KeyValueStore, @unchecked Sendable {
    private let defaults: UserDefaults

    init(_ defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func data(forKey key: String) -> Data? {
        defaults.data(forKey: key)
    }

    func set(_ data: Data?, forKey key: String) {
        defaults.set(data, forKey: key)
    }
}
