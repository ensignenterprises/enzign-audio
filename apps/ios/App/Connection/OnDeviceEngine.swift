import EnzignCore
import Foundation
import Transport

/**
 * The Go library engine in server/embedded, bound through gomobile into the
 * same framework as the tunnel (ADR 0020). Its files are left out of backups.
 */
final class OnDeviceEngine: LocalEngine, @unchecked Sendable {
    private let lock = NSLock()
    private let folder: URL
    private var engine: EmbeddedEngine?

    /** Everything the library inside this app keeps. */
    static var libraryFolder: URL { .applicationSupportDirectory.appending(path: "on-device-library", directoryHint: .isDirectory) }

    init(folder: URL = OnDeviceEngine.libraryFolder) {
        self.folder = folder
    }

    func open() throws -> LANConnection {
        try lock.withLock {
            let running = try engine ?? start()
            engine = running
            return LANConnection(address: running.address(), pin: running.pin(), credential: running.credential())
        }
    }

    func resume() -> Bool {
        lock.withLock {
            guard let engine else { return true }
            do {
                try engine.relisten()
                return true
            } catch {
                return false
            }
        }
    }

    func close() {
        lock.withLock { stop() }
    }

    func deleteLibrary() throws {
        try lock.withLock {
            stop()
            removeDeleted()
            guard FileManager.default.fileExists(atPath: folder.path) else { return }
            // Rename first, so an app closed midway can't open half a library.
            try FileManager.default.moveItem(at: folder, to: deleted)
            removeDeleted()
        }
    }

    func sweep() {
        lock.withLock { removeDeleted() }
    }

    private var deleted: URL { folder.deletingLastPathComponent().appending(path: folder.lastPathComponent + "-deleted") }

    private func removeDeleted() {
        try? FileManager.default.removeItem(at: deleted)
    }

    private func start() throws -> EmbeddedEngine {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var excluded = folder
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try excluded.setResourceValues(values)
        var error: NSError?
        guard let started = EmbeddedOpen(folder.path, MediaFormats.playable, &error), error == nil else {
            throw error ?? CocoaError(.fileReadUnknown)
        }
        return started
    }

    private func stop() {
        try? engine?.close()
        engine = nil
    }
}
