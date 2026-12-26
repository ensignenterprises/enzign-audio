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

    func testRejectsBadPacks() {
        XCTAssertThrowsError(try CustomVoices.validate(Data(count: 256)))
        XCTAssertThrowsError(try CustomVoices.validate(Data(repeating: 255, count: CustomVoices.bytes)))
    }
}
