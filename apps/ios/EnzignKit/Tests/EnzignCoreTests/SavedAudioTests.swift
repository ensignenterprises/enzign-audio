@testable import EnzignCore
import Foundation
import XCTest

final class SavedAudioTests: XCTestCase {
    private final class Clock: @unchecked Sendable { var now = Date() }

    private var root: URL!
    private let clock = Clock()
    private let bytes = Data((0..<(Int(TrackPieces.pieceSize) * 2 + 1000)).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ $0 >> 9) })
    private var version: TrackVersion { TrackVersion(tag: "\"first\"", length: Int64(bytes.count), type: "audio/flac") }

    override func setUp() {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }

    override func tearDown() { try? FileManager.default.removeItem(at: root) }

    private func audio(limit: Int64 = 1 << 40, spare: Int64 = 0) -> SavedAudio {
        SavedAudio(folder: root.appendingPathComponent("audio"), limit: limit, spare: spare) { [clock] in clock.now }
    }

    /** Saves the bytes from [start] as they would arrive, in uneven chunks. */
    private func save(_ track: TrackPieces, _ version: TrackVersion, from start: Int = 0) {
        track.begin(version)
        var collector = PieceCollector(track: track, version: version)
        var position = start
        while position < bytes.count {
            let chunk = bytes.dropFirst(position).prefix(70_001)
            collector.add(chunk, at: Int64(position))
            position += chunk.count
        }
    }

    private func load(_ track: TrackPieces, _ version: TrackVersion, from start: Int = 0) -> Data {
        var data = Data()
        while let piece = track.read(version, from: Int64(start + data.count)) { data.append(piece) }
        return data
    }

    func testReadsBackWhatArrivedAlsoAfterARestart() {
        save(audio().track("/one"), version)
        let track = audio().track("/one")
        XCTAssertEqual(track.version, version)
        XCTAssertTrue(track.isMostlySaved(version))
        XCTAssertEqual(load(track, version), bytes)
        XCTAssertEqual(load(track, version, from: 700_000), bytes.dropFirst(700_000))
        XCTAssertNil(track.read(version, from: Int64(bytes.count)))
        XCTAssertNil(audio().track("/two").version)
    }

    func testFindsTheGapBeforeTheNextPiece() {
        let track = audio().track("/one")
        let piece = TrackPieces.pieceSize
        // The first two pieces are incomplete, so only the last one is kept.
        save(track, version, from: Int(piece) + 5)
        XCTAssertNil(track.read(version, from: 0))
        XCTAssertFalse(track.isMostlySaved(version))
        XCTAssertEqual(track.missingUntil(version, from: 0), piece * 2)
        XCTAssertEqual(track.missingUntil(version, from: piece * 2), Int64(bytes.count))
        XCTAssertEqual(track.read(version, from: piece * 2)?.count, 1000)
    }

    func testAPieceCanArriveInSeveralRequests() {
        let track = audio().track("/one")
        track.begin(version)
        var collector = PieceCollector(track: track, version: version)
        // The player drops a request, reads the end, and then goes on a little before where it was.
        collector.add(bytes.prefix(100_000), at: 0)
        collector.add(bytes.suffix(500), at: Int64(bytes.count) - 500)
        collector.add(bytes.dropFirst(90_000).prefix(20_000), at: 90_000)
        collector.add(bytes.dropFirst(110_000), at: 110_000)
        XCTAssertEqual(load(track, version), bytes)
        // A hole can't be filled with what comes after it.
        let other = audio().track("/two")
        other.begin(version)
        var gaps = PieceCollector(track: other, version: version)
        gaps.add(bytes.prefix(1000), at: 0)
        gaps.add(bytes.dropFirst(2000).prefix(Int(TrackPieces.pieceSize)), at: 2000)
        XCTAssertNil(other.read(version, from: 0))
    }

    func testANewVersionReplacesTheOld() {
        let track = audio().track("/one")
        save(track, version)
        let retagged = TrackVersion(tag: "\"second\"", length: version.length, type: version.type)
        XCTAssertNil(track.read(retagged, from: 0))
        track.begin(retagged)
        XCTAssertEqual(track.version, retagged)
        XCTAssertNil(track.read(version, from: 0))
        // A download that started before the change can't bring the old pieces back.
        var late = PieceCollector(track: track, version: version)
        late.add(bytes, at: 0)
        XCTAssertNil(track.read(version, from: 0))
        track.forget()
        XCTAssertNil(track.version)
    }

    func testAsksTheServerAgainAfterAWhile() {
        let track = audio().track("/one")
        XCTAssertFalse(track.recentlyChecked)
        track.begin(version)
        XCTAssertTrue(track.recentlyChecked)
        clock.now += 11 * 60
        XCTAssertFalse(track.recentlyChecked)
        track.checked()
        XCTAssertTrue(track.recentlyChecked)
    }

    func testChecksASmallerCopyAgainAtHome() {
        for away in [true, false] {
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: folder) }
            let track = SavedAudio(folder: folder, spare: 0, savesData: { away }).track("/one")
            track.begin(TrackVersion(tag: "\"high-synthetic\"", length: 10, type: "audio/mp4"))
            XCTAssertEqual(track.recentlyChecked, away)
            track.begin(version)
            XCTAssertTrue(track.recentlyChecked)
        }
    }

    func testRemovesTheTrackPlayedLongestAgo() {
        let audio = audio(limit: Int64(bytes.count) * 2 + 10_000)
        for name in ["/one", "/two", "/three"] {
            clock.now += 3600
            save(audio.track(name), version)
        }
        XCTAssertNil(audio.track("/one").version)
        XCTAssertEqual(load(audio.track("/two"), version), bytes)
        XCTAssertEqual(load(audio.track("/three"), version), bytes)
    }

    func testSavesNothingWithoutATagOrRoomOrAfterClosing() {
        let untagged = TrackVersion(tag: "", length: version.length, type: version.type)
        let closed = audio()
        closed.close()
        for (audio, version) in [(audio(), untagged), (audio(spare: .max), version), (audio(limit: 1000), version), (closed, version)] {
            save(audio.track("/one"), version)
            XCTAssertNil(audio.track("/one").version)
        }
    }

    func testAFullDeviceStillForgets() {
        save(audio().track("/one"), version)
        let full = audio(spare: .max).track("/one")
        XCTAssertEqual(full.version, version)
        full.forget()
        XCTAssertNil(full.version)
    }

    func testRemovingAServerTakesItsFolderAwayAtOnce() async throws {
        let caches = ServerCaches(root: root)
        let ids = [UUID(), UUID(), UUID()]
        for id in ids { save(SavedAudio(folder: caches.folder(for: id), spare: 0).track("/one"), version) }
        let removal = caches.remove(ids[0])
        XCTAssertFalse(FileManager.default.fileExists(atPath: caches.folder(for: ids[0]).path))
        await removal.value
        // The next launch finds a server that was removed as the app closed.
        await caches.sweep(keeping: [ids[1]]).value
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: root.path), [ids[1].uuidString])
    }

    func testNamesAreStableAndDifferent() {
        XCTAssertEqual(stableName("/one"), stableName("/one"))
        XCTAssertEqual(Set((0..<5000).map { stableName("/api/v1/media/tracks/\($0)") }).count, 5000)
        XCTAssertTrue((0..<200).allSatisfy { stableName("\($0)").count == 32 })
    }
}
