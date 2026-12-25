@testable import EnzignArchive
import EnzignCore
import Foundation
import XCTest

/** Saves and finds chosen files again, as after the app was closed. */
final class FileImportStoreTests: XCTestCase {
    private var root: URL!
    private var library: URL!
    private var computer: URL!

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        library = root.appending(path: "library", directoryHint: .isDirectory)
        computer = root.appending(path: "Documents", directoryHint: .isDirectory)
        for folder in [library!, computer!] {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        }
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: root)
    }

    private func store() -> FileImportStore { FileImportStore(folder: library, computerFolder: computer) }

    private func put(_ path: String) throws -> URL {
        let file = root.appending(path: path)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(path.utf8).write(to: file)
        return file
    }

    private func pending(_ source: any UploadSource) -> PendingImport {
        PendingImport(source: source, request: .init(rootId: "m", fileName: source.name, folder: "My music", size: source.size))
    }

    func testFindsEveryKindOfFileAgain() async throws {
        let single = try XCTUnwrap(PickedFile(put("single.mp3")))
        _ = try put("Chosen/Album/1.mp3")
        _ = try put("Chosen/2.mp3")
        let folder = PickedFile.folder(root.appending(path: "Chosen", directoryHint: .isDirectory))
        XCTAssertEqual(folder.files.map(\.folders), [["Chosen"], ["Chosen", "Album"]])
        _ = try put("Documents/Artist/3.mp3")
        let copied = try XCTUnwrap(ComputerFile(path: "Artist/3.mp3", size: Int64("Documents/Artist/3.mp3".utf8.count), root: computer))
        store().write(([single] + folder.files + [copied]).map(pending))

        let found = store().read()
        XCTAssertEqual(found.map(\.request.fileName), ["single.mp3", "2.mp3", "1.mp3", "3.mp3"])
        XCTAssertEqual(Set(found.map(\.request.folder)), ["My music"])
        var contents: [String] = []
        for item in found {
            let data = try await item.source.read(at: 0, count: 100)
            contents.append(String(decoding: data, as: UTF8.self))
        }
        XCTAssertEqual(contents, ["single.mp3", "Chosen/2.mp3", "Chosen/Album/1.mp3", "Documents/Artist/3.mp3"])
        store().write([])
        XCTAssertTrue(store().read().isEmpty)
    }

    func testAFileThatChangedOrWentAwayFails() async throws {
        let changed = try put("changed.mp3"), gone = try put("gone.mp3")
        store().write([pending(try XCTUnwrap(PickedFile(changed))), pending(try XCTUnwrap(PickedFile(gone)))])
        try Data("a longer file than before".utf8).write(to: changed)
        try FileManager.default.removeItem(at: gone)
        let found = store().read()
        XCTAssertEqual(found.count, 2)
        for item in found {
            do {
                _ = try await item.source.read(at: 0, count: 5)
                XCTFail("\(item.source.name) was read")
            } catch {}
        }
    }

    /** The list can still name files that were added, and so removed, just before the app closed. */
    func testForgetsComputerFilesTheLibraryAlreadyHas() throws {
        let files = try ["1.mp3", "2.mp3"].map { name in
            _ = try put("Documents/" + name)
            return try XCTUnwrap(ComputerFile(path: name, size: Int64("Documents/".count + name.count), root: computer))
        }
        store().write(files.map(pending))
        files[0].added()
        XCTAssertEqual(store().read().map(\.request.fileName), ["2.mp3"])
    }

    func testADamagedListIsIgnored() throws {
        try Data("not json".utf8).write(to: library.appending(path: "adding.json"))
        XCTAssertTrue(store().read().isEmpty)
        XCTAssertTrue(store().hasRoom(for: 0))
    }
}
