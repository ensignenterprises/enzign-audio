import Foundation

/** The stories this device plays cleaned up, remembered for each pairing. */
public final class CleanVoices: Sendable {
    private let store: KeyValueStore
    private let prefix: String

    public init(store: KeyValueStore, pairingKey: String) {
        self.store = store
        prefix = "playback.cleanVoice.\(pairingKey)."
    }

    public func contains(_ book: String) -> Bool { store.data(forKey: prefix + book) != nil }

    func set(_ book: String, clean: Bool) { store.set(clean ? Data([1]) : nil, forKey: prefix + book) }
}
