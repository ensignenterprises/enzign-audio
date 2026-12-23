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

    init(folder: URL = .applicationSupportDirectory.appending(path: "on-device-library", directoryHint: .isDirectory)) {
        self.folder = folder
    }

    func open() throws -> LANConnection {
        try lock.withLock {
            let running = try engine ?? start()
            engine = running
            return LANConnection(address: running.address(), pin: running.pin(), credential: running.credential())
        }
    }

    func resume() {
        lock.withLock { try? engine?.relisten() }
    }

    func close() {
        lock.withLock { stop() }
    }

    func deleteLibrary() throws {
        try lock.withLock {
            stop()
            guard FileManager.default.fileExists(atPath: folder.path) else { return }
            try FileManager.default.removeItem(at: folder)
        }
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
