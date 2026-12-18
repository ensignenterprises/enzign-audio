import EnzignCore
import Foundation

@MainActor
final class PlaybackPersistence {
    private var store: LocalPlaybackStore?
    private var needsSnapshot = false
    private var lastWrite = Date.distantPast

    func attach(pairingKey: String?) -> LocalPlaybackHistory {
        store = nil
        needsSnapshot = false
        lastWrite = .distantPast
        guard let pairingKey, let pairingID = UUID(uuidString: pairingKey),
              var directory = try? FileManager.default.url(
                  for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
              ).appendingPathComponent("Playback", isDirectory: true)
        else { return LocalPlaybackHistory() }
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
            store = LocalPlaybackStore(directory: directory, pairingID: pairingID)
            return store?.load() ?? LocalPlaybackHistory()
        } catch {
            return LocalPlaybackHistory()
        }
    }

    func save(_ history: LocalPlaybackHistory, cursor: LocalPlaybackCursor, queueChanged: Bool, force: Bool) {
        needsSnapshot = needsSnapshot || queueChanged
        let now = Date()
        guard force || now.timeIntervalSince(lastWrite) >= 5 else { return }
        do {
            if needsSnapshot { try store?.save(history) }
            else { try store?.checkpoint(cursor) }
            needsSnapshot = false
            lastWrite = now
        } catch {
            // Keep any unsaved revision pending for the next local write.
        }
    }
}
