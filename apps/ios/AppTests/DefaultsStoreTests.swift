@testable import EnzignArchive
import EnzignCore
import Foundation
import XCTest

final class DefaultsStoreTests: XCTestCase {
    private let suite = UUID().uuidString
    private let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    private lazy var defaults = UserDefaults(suiteName: suite)!
    private var store: DefaultsStore { DefaultsStore(defaults, folder: folder) }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: folder)
        super.tearDown()
    }

    func testActivitySurvivesRestartOutsideBackupsAndStaysWithItsPairing() throws {
        let entry = ShelfEntry(id: "story", title: "Synthetic story", artist: nil, isBook: true)
        let position = BookPosition(bookId: "story", partId: "part", positionMs: 12, updatedAt: Date(timeIntervalSince1970: 42))
        let first = store
        PlayLog(store: first, pairingKey: "a").record(entry)
        PositionLog(store: first, pairingKey: "a").save(position)
        first.set(Data([1]), forKey: "playback.cleanVoice.a.story")

        XCTAssertEqual(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        XCTAssertNil(defaults.object(forKey: "plays-a"))
        XCTAssertNil(defaults.object(forKey: "positions-a"))
        XCTAssertNil(defaults.object(forKey: "playback.cleanVoice.a.story"))
        let again = store
        XCTAssertEqual(PlayLog(store: again, pairingKey: "a").plays.map(\.entry), [entry])
        XCTAssertEqual(PositionLog(store: again, pairingKey: "a").pending(), [position])
        XCTAssertTrue(CleanVoices(store: again, pairingKey: "a").contains("story"))
        XCTAssertTrue(PlayLog(store: again, pairingKey: "b").plays.isEmpty)
    }

    func testUnsentNoteMigratesOnReadWithoutPuttingTheTitleInAPath() throws {
        let book = SharedBook(id: "id", title: "../Private/" + String(repeating: "a", count: 300), format: .txt, sizeBytes: 4)
        let key = "unsent-place-a/\(book.title).txt"
        let mark = ReaderMark(chapter: 1, item: 1, note: "Synthetic note")
        let place = SharedReading(revision: 1, chapter: 1, item: 1, offset: 0, percent: 10, marks: [mark])
        let json = String(decoding: try JSONEncoder().encode(place), as: UTF8.self)
        let old = Data(#"{"base":\#(json),"place":\#(json),"sent":["fingerprint"]}"#.utf8)
        defaults.set(old, forKey: key)
        let unsent = UnsentPlaces(store: store, pairingKey: "a")
        XCTAssertEqual(defaults.data(forKey: key), old)
        XCTAssertEqual(unsent[book]?.place.marks, [mark])
        XCTAssertNil(defaults.object(forKey: key))
        XCTAssertEqual(store.data(forKey: key), old)
        XCTAssertNil(UnsentPlaces(store: store, pairingKey: "b")[book])

        let files = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
        XCTAssertEqual(files.count, 1)
        XCTAssertFalse(try XCTUnwrap(files.first).lastPathComponent.contains("Private"))
        store.set(nil, forKey: key)
        XCTAssertNil(unsent[book])
    }

    func testACompletedWriteWinsOverStaleDefaultsAndClearingCannotRestoreThem() {
        let key = "plays-a"
        store.set(Data([2]), forKey: key)
        defaults.set(Data([1]), forKey: key)
        XCTAssertEqual(store.data(forKey: key), Data([2]))
        XCTAssertNil(defaults.object(forKey: key))
        defaults.set(Data([1]), forKey: key)
        store.set(nil, forKey: key)
        XCTAssertNil(defaults.object(forKey: key))
        XCTAssertNil(store.data(forKey: key))
    }

    func testFailedMigrationKeepsTheOriginalAndRetriesTheLatestEdit() throws {
        let key = "unsent-place-a/Book.txt"
        let blocked = folder.appendingPathComponent("activity", isDirectory: true)
        try Data().write(to: URL(fileURLWithPath: folder.path))
        let first = DefaultsStore(defaults, folder: blocked)
        defaults.set(Data([1]), forKey: key)
        XCTAssertEqual(first.data(forKey: key), Data([1]))
        XCTAssertEqual(defaults.data(forKey: key), Data([1]))
        first.set(Data([2]), forKey: key)
        XCTAssertEqual(first.data(forKey: key), Data([2]))
        XCTAssertEqual(defaults.data(forKey: key), Data([1]))
        first.set(Data([3]), forKey: "plays-a")
        XCTAssertNil(defaults.object(forKey: "plays-a"))

        try FileManager.default.removeItem(at: URL(fileURLWithPath: folder.path))
        XCTAssertEqual(first.data(forKey: key), Data([2]))
        XCTAssertEqual(first.data(forKey: "plays-a"), Data([3]))
        XCTAssertNil(defaults.object(forKey: key))
        let again = DefaultsStore(defaults, folder: blocked)
        XCTAssertEqual(again.data(forKey: key), Data([2]))
        XCTAssertEqual(again.data(forKey: "plays-a"), Data([3]))
    }

    func testUpgradeAlsoMovesInactiveProfilesAndLegacyStringIDs() {
        let key = "reader.lastShared.profile-b"
        defaults.set("book-id", forKey: key)
        defaults.set(Data([3]), forKey: "plays-a")
        store.migrateActivity()
        XCTAssertNil(defaults.object(forKey: key))
        XCTAssertNil(defaults.object(forKey: "plays-a"))
        store.migrateActivity()
        XCTAssertEqual(store.data(forKey: key), Data("book-id".utf8))
        XCTAssertEqual(store.data(forKey: "plays-a"), Data([3]))
    }

    func testPairingIndexAndSetupSettingsStillUseDefaults() {
        for key in ["saved-pairings", "setup-dismissed-a"] {
            store.set(Data([1]), forKey: key)
            XCTAssertEqual(defaults.data(forKey: key), Data([1]))
            XCTAssertEqual(store.data(forKey: key), Data([1]))
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
    }
}
