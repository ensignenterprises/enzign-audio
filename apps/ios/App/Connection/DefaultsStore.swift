import CryptoKit
import EnzignCore
import Foundation

/** Keeps library data out of the backed-up preferences domain. */
final class DefaultsStore: KeyValueStore, @unchecked Sendable {
    private let defaults: UserDefaults
    private let folder: URL
    private let lock = NSLock()
    // KeyValueStore can't report a failed write. Keep the latest change, including
    // a deletion, for the next access without ever writing it back to defaults.
    private struct Change { let data: Data? }
    private var pending: [String: Change] = [:]

    init(
        _ defaults: UserDefaults = .standard,
        folder: URL = .applicationSupportDirectory.appending(path: "LibraryActivity", directoryHint: .isDirectory)
    ) {
        self.defaults = defaults
        self.folder = folder
    }

    private func isActivity(_ key: String) -> Bool {
        key.hasPrefix("plays-") || key.hasPrefix("unsent-place-") || key.hasPrefix("reader.lastShared.") ||
            key.hasPrefix("positions-") || key.hasPrefix("playback.cleanVoice.")
    }

    // Include books and profiles the listener may never open again.
    func migrateActivity() {
        for key in defaults.dictionaryRepresentation().keys where isActivity(key) {
            _ = data(forKey: key)
        }
    }

    private func legacyActivity(_ key: String) -> Data? {
        if key.hasPrefix("reader.lastShared."), let id = defaults.string(forKey: key) {
            return Data(id.utf8)
        }
        return defaults.data(forKey: key)
    }

    private func file(forKey key: String) -> URL? {
        guard isActivity(key) else { return nil }
        // A shared book's key contains its title and may include path separators.
        let name = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        return folder.appendingPathComponent(name)
    }

    func data(forKey key: String) -> Data? {
        guard let file = file(forKey: key) else { return defaults.data(forKey: key) }
        return lock.withLock {
            if let change = pending[key] {
                save(change.data, forKey: key, to: file)
                return change.data
            }
            do {
                let data = try Data(contentsOf: file)
                // A crash after the atomic write may have left a stale preference.
                if defaults.object(forKey: key) != nil { defaults.removeObject(forKey: key) }
                return data
            } catch CocoaError.fileReadNoSuchFile {
                guard let legacy = legacyActivity(key) else { return nil }
                save(legacy, forKey: key, to: file)
                return legacy
            } catch {
                // An inaccessible file may hold a newer value. Never migrate over it.
                return legacyActivity(key)
            }
        }
    }

    func set(_ data: Data?, forKey key: String) {
        guard let file = file(forKey: key) else {
            defaults.set(data, forKey: key)
            return
        }
        lock.withLock { save(data, forKey: key, to: file) }
    }

    private func save(_ data: Data?, forKey key: String, to file: URL) {
        do {
            if let data {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                var directory = folder
                var values = URLResourceValues()
                values.isExcludedFromBackup = true
                try directory.setResourceValues(values)
                try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            } else {
                do { try FileManager.default.removeItem(at: file) }
                catch CocoaError.fileNoSuchFile { /* Only the legacy value could remain. */ }
            }
            defaults.removeObject(forKey: key)
            pending.removeValue(forKey: key)
        } catch {
            pending[key] = Change(data: data)
        }
    }
}
