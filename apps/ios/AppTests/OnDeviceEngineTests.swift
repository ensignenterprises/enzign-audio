@testable import EnzignArchive
import EnzignCore
import Foundation
import XCTest

/** Runs the real Go engine in the app, through the app's own networking. */
@MainActor
final class OnDeviceEngineTests: XCTestCase {
    private var folder: URL!
    private var engine: OnDeviceEngine!

    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        engine = OnDeviceEngine(folder: folder)
    }

    override func tearDown() async throws {
        try engine.deleteLibrary()
    }

    private func connect() throws -> DeviceConnection {
        let record = try PairingRecord(lan: engine.open(), onDevice: true)
        return DeviceConnection(record: record, pairingID: UUID(), networking: AppNetworking()) {}
    }

    func testAddsReadsAndDeletesASongWithoutAServer() async throws {
        let song = folder.deletingLastPathComponent().appending(path: "Synthetic song \(UUID().uuidString).wav")
        try Self.silence(seconds: 2).write(to: song)
        defer { try? FileManager.default.removeItem(at: song) }
        let session = LibrarySession(connection: try connect(), defaults: DefaultsStore(UserDefaults(suiteName: UUID().uuidString)!))
        await session.start()
        XCTAssertTrue(session.emptyOnDevice)

        await session.uploads.refresh()
        let music = try XCTUnwrap(session.uploads.policy?.folders.first { $0.kind == .music })
        session.uploads.add(AudioPick(files: [try XCTUnwrap(PickedFile(song))]), to: music)
        try await until { session.uploads.changes > 0 }
        XCTAssertEqual(session.uploads.items.map(\.state), [.done(existing: false)])
        await session.libraryChanged()
        let album = try XCTUnwrap(session.albums.entries.first)
        let detail = try await session.client.getLibraryAlbum(path: .init(albumId: album.itemId)).ok.body.json
        let track = try XCTUnwrap(detail.tracks.first)
        XCTAssertEqual(track.durationMs, 2000)

        let request = try session.connection.routes.mediaRequest(path: MediaFormats.path(track.mediaUrl), route: .home)
        let lan = try XCTUnwrap(session.connection.record.lan)
        let pinned = URLSession.enzign(server: try PinnedServer(address: lan.address, pin: lan.pin), timeout: 5)
        let (bytes, _) = try await pinned.data(for: request)
        XCTAssertEqual(bytes, try Data(contentsOf: song))

        let gone = await session.delete([track])
        XCTAssertEqual(gone.count, 1)
        XCTAssertTrue(session.emptyOnDevice)
    }

    func testKeepsWorkingAfterTheAppWasSuspended() async throws {
        let connection = try connect()
        _ = try await connection.client.getMe().ok
        XCTAssertTrue(engine.resume())
        _ = try await connection.client.getMe().ok
        XCTAssertEqual(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
    }

    func testFinishesADeletionTheAppWasClosedDuring() async throws {
        let left = folder.deletingLastPathComponent().appending(path: folder.lastPathComponent + "-deleted")
        try FileManager.default.createDirectory(at: left, withIntermediateDirectories: true)
        engine.sweep()
        XCTAssertFalse(FileManager.default.fileExists(atPath: left.path))
        _ = try engine.open()
        try engine.deleteLibrary()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: left.path))
    }

    private func until(_ done: () -> Bool) async throws {
        for _ in 0 ..< 200 where !done() { try await Task.sleep(for: .milliseconds(50)) }
        XCTAssertTrue(done())
    }

    /** 16-bit mono WAV at 8 kHz. */
    private static func silence(seconds: Int) -> Data {
        let rate = 8000, bytes = rate * 2 * seconds
        var data = Data("RIFF".utf8)
        func number<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        number(UInt32(36 + bytes))
        data.append(Data("WAVEfmt ".utf8))
        number(UInt32(16)); number(UInt16(1)); number(UInt16(1)); number(UInt32(rate)); number(UInt32(rate * 2)); number(UInt16(2)); number(UInt16(16))
        data.append(Data("data".utf8))
        number(UInt32(bytes))
        data.append(Data(count: bytes))
        return data
    }
}
