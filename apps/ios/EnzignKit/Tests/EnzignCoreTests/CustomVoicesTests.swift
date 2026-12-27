import EnzignCore
import Foundation
import XCTest

final class CustomVoicesTests: XCTestCase {
    func testLocalPackRoundTripAndRemoval() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let store = CustomVoices(root: url)
        XCTAssertTrue(try store.list().isEmpty)
        let rows = Data(repeating: 1, count: CustomVoices.bytes)
        let voice = try store.save(name: "  Night reader ", pack: rows)
        XCTAssertEqual(voice.name, "Night reader")
        XCTAssertEqual(try CustomVoices(root: url).list(), [voice])
        XCTAssertEqual(try store.pack(voice.id), rows)
        XCTAssertThrowsError(try store.save(name: "night READER", pack: rows))
        XCTAssertThrowsError(try store.remove("custom-../"))
        XCTAssertThrowsError(try store.remove("af_heart"))
        try store.remove(voice.id)
        XCTAssertTrue(try store.list().isEmpty)
        XCTAssertThrowsError(try store.pack(voice.id))
    }

    func testLaunchDiscardsWhatACrashLeftBehindAndNothingElse() throws {
        let fm = FileManager.default
        let base = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? fm.removeItem(at: base) }
        let root = base.appendingPathComponent("voices"), temporary = base.appendingPathComponent("tmp")
        try fm.createDirectory(at: temporary, withIntermediateDirectories: true)
        let store = CustomVoices(root: root)
        store.discardLeftovers(recordings: temporary)
        let voice = try store.save(name: "Nana", pack: Data(repeating: 1, count: CustomVoices.bytes))

        let recording = CustomVoices.newRecording(in: temporary)
        let other = temporary.appendingPathComponent("import.caf")
        for url in [recording, other] { try Data([1]).write(to: url) }
        let draft = root.appendingPathComponent(".\(UUID().uuidString)")
        try fm.createDirectory(at: draft, withIntermediateDirectories: false)
        try Data("Nana".utf8).write(to: draft.appendingPathComponent("name"))

        store.discardLeftovers(recordings: temporary)
        XCTAssertFalse(fm.fileExists(atPath: recording.path))
        XCTAssertFalse(fm.fileExists(atPath: draft.path))
        XCTAssertTrue(fm.fileExists(atPath: other.path))
        XCTAssertEqual(try store.list(), [voice])
    }

    func testRejectsBadPacks() {
        XCTAssertThrowsError(try CustomVoices.validate(Data(count: 256)))
        XCTAssertThrowsError(try CustomVoices.validate(Data(repeating: 255, count: CustomVoices.bytes)))
    }
}
