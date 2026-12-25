import EnzignAPI
@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

@MainActor
final class ImportQueueTests: XCTestCase {
    private let library = FakeLibrary()
    private let store = FakeStore()

    private func open() async -> UploadsModel {
        let model = UploadsModel(client: makeClient(library), onDevice: true, store: store)
        await model.resume()
        return model
    }

    private func music(_ model: UploadsModel) throws -> UploadFolder {
        try XCTUnwrap(model.policy?.folders.first { $0.kind == .music })
    }

    private func songs(_ names: String...) -> AudioPick { AudioPick(files: names.map { Song(name: $0) }) }

    private func until(_ done: () -> Bool) async throws {
        for _ in 0 ..< 500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(done())
    }

    func testAFolderAddsItsMusicInOrderAndLeavesTheRest() async throws {
        let model = await open()
        let folders = ["Music", "Album"]
        let files = ["10.mp3", "cover.jpg", "._2.mp3", "2.mp3"].map { Song(name: $0, folders: folders) }
        XCTAssertTrue(model.add(AudioPick(files: files, folder: "/music"), to: try music(model)))
        try await until { !model.counts.busy }
        XCTAssertEqual(library.stored, ["My music/Music/Album/2.mp3", "My music/Music/Album/10.mp3"])
        XCTAssertFalse(model.add(AudioPick(files: [files[1]], folder: "/music"), to: try music(model)))
        // Files chosen by hand say why they weren't added.
        XCTAssertTrue(model.add(AudioPick(files: [files[1]]), to: try music(model)))
        XCTAssertEqual(model.items.last?.state, .refused)
    }

    func testAddingAgainOnlyAddsWhatIsNew() async throws {
        let model = await open()
        model.add(songs("1.mp3", "2.mp3"), to: try music(model))
        try await until { !model.counts.busy }
        model.clearFinished()
        model.add(songs("1.mp3", "2.mp3", "3.mp3"), to: try music(model))
        try await until { !model.counts.busy }
        XCTAssertEqual(model.counts, UploadCounts(total: 3, added: 1, existing: 2))
        XCTAssertEqual(model.counts.summary(onDevice: true), "1 added · 2 already in your library")
    }

    func testGoesOnAfterTheAppWasClosed() async throws {
        library.hold(true)
        let first = await open()
        first.add(songs("1.mp3", "2.mp3", "3.mp3"), to: try music(first))
        XCTAssertEqual(first.counts.summary(onDevice: true), "Adding 1 of 3")
        try await until { self.store.names.count == 3 }
        first.close()
        library.hold(false)

        let second = await open()
        try await until { second.counts.total == 3 && !second.counts.busy }
        XCTAssertEqual(Set(library.stored), ["My music/1.mp3", "My music/2.mp3", "My music/3.mp3"])
        try await until { self.store.names.isEmpty }
        let third = await open()
        XCTAssertEqual(third.counts.total, 0)
    }

    func testStoppingLeavesOutTheRestForGood() async throws {
        let model = await open()
        model.add(songs("1.mp3"), to: try music(model))
        try await until { !model.counts.busy }
        library.hold(true)
        model.add(songs("a.mp3", "b.mp3"), to: try music(model))
        model.stop()
        XCTAssertEqual(model.counts, UploadCounts(total: 1, added: 1))
        library.hold(false)
        model.add(songs("c.mp3"), to: try music(model))
        try await until { !model.counts.busy }
        XCTAssertEqual(library.stored.filter { !$0.hasSuffix("a.mp3") }, ["My music/1.mp3", "My music/c.mp3"])
        try await until { self.store.names.isEmpty }
    }

    func testWaitsForFreeSpace() async throws {
        store.room = false
        let model = await open()
        model.add(songs("1.mp3"), to: try music(model))
        try await until { model.noSpace }
        XCTAssertTrue(model.counts.busy && library.stored.isEmpty)
        store.room = true
        model.start()
        try await until { !model.counts.busy }
        XCTAssertFalse(model.noSpace)
    }
}

final class ImportNamesTests: XCTestCase {
    private func targets(_ kind: LibraryKind, _ pick: AudioPick) -> [String] {
        pick.files.map(UploadNames.folders(kind: kind, pick: pick, base: "My music"))
    }

    func testPartsPickedTogetherBecomeOneBook() {
        let book = [Song(name: "Tale 2.mp3"), Song(name: "Tale 1.mp3")]
        let parts = targets(.spoken, AudioPick(files: book))
        XCTAssertEqual(Set(parts).count, 1)
        XCTAssertNotNil(parts[0].wholeMatch(of: /My music\/Tale 1 [0-9a-f]{8}\/Tale 1/))
        XCTAssertEqual(Set(targets(.spoken, AudioPick(files: book.reversed()))), Set(parts))
        XCTAssertNotEqual(targets(.spoken, AudioPick(files: [book[0], Song(name: "Tale 1.mp3", size: 9)])), parts)
        XCTAssertEqual(targets(.music, AudioPick(files: book)), ["My music", "My music"])
    }

    func testAFolderKeepsItsFolders() {
        let files = [Song(name: "Loose.m4b", folders: ["Books"]), Song(name: "01.mp3", folders: ["Books", "Emma: a novel", "CD 1"])]
        XCTAssertEqual(targets(.music, AudioPick(files: files, folder: "/a")), ["My music/Books", "My music/Books/Emma_ a novel/CD 1"])
        let spoken = targets(.spoken, AudioPick(files: files, folder: "/a"))
        XCTAssertNotNil(spoken[1].wholeMatch(of: /My music\/Books [0-9a-f]{8}\/Books\/Emma_ a novel\/CD 1/))
        XCTAssertNotEqual(targets(.spoken, AudioPick(files: files, folder: "/b")), spoken)
    }

    func testDeepAndLongFoldersFitTheServersLimits() {
        let deep = Song(name: "a.mp3", folders: (1 ... 12).map { "Level \($0)" })
        let long = Song(name: "a.mp3", folders: (1 ... 6).map { "\($0)" + String(repeating: "曲", count: 60) })
        let dotted = Song(name: "a.mp3", folders: ["J.S. Bach - The Well-Tempered Clavier, " + String(repeating: "Book and Fugue ", count: 6)])
        for kind in [LibraryKind.music, .spoken] {
            for song in [deep, long, dotted] {
                let target = targets(kind, AudioPick(files: [song], folder: "/a"))[0]
                XCTAssertLessThanOrEqual(target.split(separator: "/").count, 8)
                XCTAssertLessThanOrEqual(target.utf8.count, 400)
                XCTAssertTrue(target.split(separator: "/").last!.hasPrefix(song.folders.last!.prefix(8)))
                XCTAssertTrue(target.split(separator: "/").allSatisfy { $0.utf8.count <= 100 && !$0.hasPrefix(".") && !$0.hasSuffix(" ") })
            }
        }
    }
}

@MainActor
final class ComputerFilesTests: XCTestCase {
    private var root: URL!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try FileManager.default.removeItem(at: root)
    }

    private func put(_ path: String) throws -> URL {
        let file = root.appendingPathComponent(path)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(path.utf8).write(to: file)
        return file
    }

    private func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: root.appendingPathComponent(path).path) }

    func testTakesTheAudioAndClearsUpBehindIt() async throws {
        _ = try put("Artist/Album/1.mp3")
        _ = try put("Artist/cover.jpg")
        _ = try put("song.mp3")
        _ = try put(".Trash/old.mp3")
        let waiting = ComputerFiles(root: root, settle: 0)
        await waiting.refresh([".mp3"])
        XCTAssertFalse(waiting.copying)
        let pick = waiting.take()
        XCTAssertTrue(waiting.files.isEmpty)
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: pick.files.map { ($0.name, $0.folders) }), ["1.mp3": ["Artist", "Album"], "song.mp3": []])
        for file in pick.files {
            let data = try await file.read(at: 0, count: 1000)
            XCTAssertEqual(data.count, Int(file.size))
            file.added()
        }
        XCTAssertFalse(exists("song.mp3") || exists("Artist/Album"))
        XCTAssertTrue(exists("Artist/cover.jpg") && exists(".Trash/old.mp3"))
    }

    func testTheRestOfABookJoinsItAfterStopping() async throws {
        for part in ["1.mp3", "2.mp3", "3.mp3"] { _ = try put("Tale/" + part) }
        _ = try put("Other/1.mp3")
        func targets() async -> [String: String] {
            let waiting = ComputerFiles(root: root, settle: 0)
            await waiting.refresh([".mp3"])
            let pick = waiting.take()
            let target = UploadNames.folders(kind: .spoken, pick: pick, base: "My music")
            return Dictionary(uniqueKeysWithValues: pick.files.map { (($0.folders + [$0.name]).joined(separator: "/"), target($0)) })
        }
        let before = await targets()
        try XCTUnwrap(ComputerFile(path: "Tale/1.mp3", size: 10, root: root)).added()
        try XCTUnwrap(ComputerFile(path: "Other/1.mp3", size: 11, root: root)).added()
        let after = await targets()
        XCTAssertEqual(before.count, 4)
        XCTAssertEqual(after.count, 2)
        XCTAssertEqual(Set(after.values), [try XCTUnwrap(before["Tale/1.mp3"])])
        XCTAssertNotEqual(before["Tale/1.mp3"], before["Other/1.mp3"])
    }

    func testAFileReplacedWhileItWaitsIsNotCutShort() async throws {
        let song = try put("song.mp3")
        let waiting = try XCTUnwrap(ComputerFile(path: "song.mp3", size: 8, root: root))
        try Data("a longer version".utf8).write(to: song)
        do {
            _ = try await waiting.read(at: 0, count: 8)
            XCTFail("read a file that changed")
        } catch {}
    }

    func testWaitsForACopyToFinish() async throws {
        _ = try put("song.mp3")
        let waiting = ComputerFiles(root: root, settle: 60)
        await waiting.refresh([".mp3"])
        XCTAssertTrue(waiting.copying)
    }

    func testKeepsAFileThatChangedAfterItWasTaken() async throws {
        let song = try put("song.mp3")
        let taken = try XCTUnwrap(ComputerFile(path: "song.mp3", size: 8, root: root))
        try Data("another version".utf8).write(to: song)
        taken.added()
        XCTAssertTrue(exists("song.mp3"))
        XCTAssertNil(ComputerFile(path: "song.mp3", size: 8, root: root))
        XCTAssertNil(ComputerFile(path: "../song.mp3", size: 15, root: root))
    }

    func testFolderListingNamesWhatICloudHasNotDownloaded() throws {
        _ = try put("Album/1.mp3")
        _ = try put("Album/.2.mp3.icloud")
        try FileManager.default.createSymbolicLink(at: root.appendingPathComponent("Album/back"), withDestinationURL: root)
        let listing = FolderListing(root)
        XCTAssertEqual(listing.files.map(\.url.lastPathComponent), ["1.mp3"])
        XCTAssertEqual(listing.inCloud, ["2.mp3"])
    }
}

private struct Song: UploadSource {
    let name: String
    var size: Int64 = 10
    var folders: [String] = []
    func read(at offset: Int64, count: Int) async throws -> Data { Data(count: min(count, Int(size - offset))) }
}

private final class FakeStore: ImportStore, @unchecked Sendable {
    private let lock = NSLock()
    private var left: [PendingImport] = []
    private var hasRoom = true

    var names: [String] { lock.withLock { left.map(\.request.fileName) } }
    var room: Bool {
        get { lock.withLock { hasRoom } }
        set { lock.withLock { hasRoom = newValue } }
    }

    func read() -> [PendingImport] { lock.withLock { left } }
    func write(_ left: [PendingImport]) { lock.withLock { self.left = left } }
    func hasRoom(for _: Int64) -> Bool { room }
}

/** Takes whole files, and like the real library doesn't store one path twice. */
private final class FakeLibrary: ClientTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var requests: [UploadRequest] = []
    private var paths: [String] = []
    private var held = false

    var stored: [String] { lock.withLock { paths } }
    /** Keeps files from finishing while true. */
    func hold(_ on: Bool) { lock.withLock { held = on } }

    func send(_ request: HTTPRequest, body: HTTPBody?, baseURL _: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
        let id = Int(request.path?.split(separator: "/").first { Int($0) != nil } ?? "")
        switch operationID {
        case "getUploadPolicy":
            return json(200, """
            {"allowed":true,"maxFileBytes":1000,"chunkBytes":100,"folders":[
              {"rootId":"m","name":"Music","kind":"music","extensions":[".mp3"]},
              {"rootId":"s","name":"Audiobooks","kind":"spoken","extensions":[".mp3",".m4b"]}]}
            """)
        case "createUpload":
            let sent = try await JSONDecoder().decode(UploadRequest.self, from: Data(collecting: XCTUnwrap(body), upTo: 1 << 16))
            let new = lock.withLock { requests.append(sent); return requests.count - 1 }
            return upload(new, 201, offset: 0)
        case "appendUpload":
            return upload(try XCTUnwrap(id), 200, offset: 10)
        case "completeUpload":
            while lock.withLock({ held }) { try await Task.sleep(for: .milliseconds(5)) }
            let index = try XCTUnwrap(id)
            let existing = lock.withLock {
                let path = "\(requests[index].folder ?? "")/\(requests[index].fileName)"
                if paths.contains(path) { return true }
                paths.append(path)
                return false
            }
            return upload(index, 200, offset: 10, existing: existing)
        default:
            return (HTTPResponse(status: .noContent), nil)
        }
    }

    private func upload(_ id: Int, _ status: Int, offset: Int, existing: Bool? = nil) -> (HTTPResponse, HTTPBody?) {
        json(status, """
        {"id":"\(id)","rootId":"m","path":"song.mp3","size":10,"offset":\(offset),"completed":\(existing != nil),
         "expiresAt":"2026-12-24T00:00:00Z","existing":\(existing ?? false)}
        """)
    }

    private func json(_ status: Int, _ text: String) -> (HTTPResponse, HTTPBody?) {
        var response = HTTPResponse(status: .init(code: status))
        response.headerFields[.contentType] = "application/json"
        return (response, HTTPBody(text))
    }
}
