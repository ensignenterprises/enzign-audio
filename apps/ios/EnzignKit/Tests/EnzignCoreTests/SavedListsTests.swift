@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

/** A server with a changing list, which names each answer's version as the real one does. */
private final class ListServer: Networking, ClientTransport, @unchecked Sendable {
    let tunnels: Tunnels = FakeTunnels()
    private let lock = NSLock()
    private var _titles: [String]
    private var _up = true
    private var _gone = false
    private var _old = true
    private var _answers: [Int] = []

    init(_ titles: [String]) { _titles = titles }

    var titles: [String] {
        get { lock.withLock { _titles } }
        set { lock.withLock { _titles = newValue } }
    }
    var up: Bool {
        get { lock.withLock { _up } }
        set { lock.withLock { _up = newValue } }
    }
    var gone: Bool {
        get { lock.withLock { _gone } }
        set { lock.withLock { _gone = newValue } }
    }
    /** Whether the server is from before large pages. */
    var old: Bool {
        get { lock.withLock { _old } }
        set { lock.withLock { _old = newValue } }
    }
    var answers: [Int] { lock.withLock { _answers } }

    func pinnedTransport(_: PinnedServer, timeout _: TimeInterval) -> any ClientTransport { self }
    func loopbackTransport(timeout _: TimeInterval) -> any ClientTransport { self }

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL _: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
        guard up else { throw URLError(.cannotConnectToHost) }
        if gone { return (HTTPResponse(status: .notFound), nil) }
        let json = operationID == "listLibraryMusic" ? songs(request.path ?? "") : albums()
        let tag = "W/\"\(stableName(json))\""
        let same = request.headerFields[.ifNoneMatch] == tag
        lock.withLock { _answers.append(same ? 304 : 200) }
        var response = HTTPResponse(status: same ? .notModified : .ok)
        response.headerFields[.contentType] = "application/json"
        response.headerFields[.cacheControl] = "private, no-cache"
        response.headerFields[.eTag] = tag
        // As URLSession hands over a compressed answer: whole, but without a known length.
        let chunks = AsyncStream<HTTPBody.ByteChunk> { stream in
            stream.yield(ArraySlice(json.utf8))
            stream.finish()
        }
        let body = HTTPBody(chunks, length: .unknown)
        return (response, same ? nil : body)
    }

    private func albums() -> String {
        let items = titles.prefix(2).map { #"{"id":"\#($0)","title":"\#($0)","trackCount":1,"hasCover":false}"# }
        return #"{"items":[\#(items.joined(separator: ","))]}"#
    }

    private func songs(_ path: String) -> String {
        let all = titles
        let query = URLComponents(string: path)?.queryItems ?? []
        let after = query.first { $0.name == "after" }?.value
        let size = !old && query.contains { $0.name == "bulk" && $0.value == "true" } ? 1000 : 100
        let from = after.flatMap { all.firstIndex(of: $0) }.map { $0 + 1 } ?? 0
        let page = all.dropFirst(from).prefix(size)
        let items = page.map {
            #"{"rootId":"root","folders":[],"track":{"id":"\#($0)","mediaUrl":"/\#($0)","title":"\#($0)","durationMs":1000,"codec":"mp3","hasCover":false,"chapters":[]}}"#
        }
        let next = from + page.count < all.count ? #","nextAfter":"\#(page.last!)""# : ""
        return #"{"items":[\#(items.joined(separator: ","))]\#(next)}"#
    }
}

@MainActor
final class SavedListsTests: XCTestCase {
    private let server = ListServer((0..<150).map { "Title\($0 + 1000)" })
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    private let id = UUID()

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    /** A new connection, as after the app restarts. */
    private func connection(saving: Bool = true) throws -> DeviceConnection {
        DeviceConnection(
            record: try PairingRecord(lan: homeLAN()), pairingID: id, networking: server,
            caches: saving ? ServerCaches(root: root) : nil
        ) {}
    }

    private func shownAlbums(saving: Bool = true) async throws -> [[String]] {
        var shown: [[String]] = []
        try await connection(saving: saving).savedFirst({ try await $0.listLibraryAlbums().ok.body.json.items.map(\.title) }) {
            shown.append($0)
        }
        return shown
    }

    func testShowsTheLastVisitAndThenOnlyWhatChanged() async throws {
        let first = Array(server.titles.prefix(2))
        var shown = try await shownAlbums()
        XCTAssertEqual(shown, [first])
        shown = try await shownAlbums()
        XCTAssertEqual(shown, [first])
        XCTAssertEqual(server.answers, [200, 304])
        server.titles = ["New", first[0]]
        shown = try await shownAlbums()
        XCTAssertEqual(shown, [first, ["New", first[0]]])
        server.up = false
        shown = try await shownAlbums()
        XCTAssertEqual(shown, [["New", first[0]]])
        // Nothing was kept here, as in the library inside the app.
        do {
            _ = try await shownAlbums(saving: false)
            XCTFail("Showed a list from nowhere")
        } catch {}
    }

    func testAPageShowsEverySongAgainWithoutLoading() async throws {
        let list = SongList(connection: try connection(), spoken: false)
        await list.refresh(changes: 0)
        XCTAssertEqual(list.songs.map(\.track.title), server.titles)
        XCTAssertTrue(list.complete)
        await list.refresh(changes: 0)
        XCTAssertEqual(server.answers, [200, 200])
        await list.refresh(changes: 0, now: true)
        XCTAssertEqual(server.answers, [200, 200, 304, 304])
        server.titles.removeFirst()
        await list.refresh(changes: 1)
        XCTAssertEqual(list.songs.map(\.track.title), server.titles)
    }

    func testALongListLoadsInFewRequests() async throws {
        server.old = false
        server.titles = (0..<1050).map { "Title\($0 + 1000)" }
        for _ in 0..<2 {
            let list = SongList(connection: try connection(), spoken: false)
            await list.refresh(changes: 0)
            XCTAssertEqual(list.songs.map(\.track.title), server.titles)
        }
        XCTAssertEqual(server.answers, [200, 200, 304, 304])
    }

    func testSongsFromTheLastVisitCanPlayWithoutTheServer() async throws {
        await SongList(connection: try connection(), spoken: false).refresh(changes: 0)
        server.up = false
        let list = SongList(connection: try connection(), spoken: false)
        await list.refresh(changes: 0)
        XCTAssertEqual(list.songs.count, 150)
        XCTAssertTrue(list.complete)
        XCTAssertFalse(list.failed)
        let stories = SongList(connection: try connection(), spoken: true)
        await stories.refresh(changes: 0)
        XCTAssertTrue(stories.failed)
    }

    func testListsFromBeforeAChangeNeverShowAgain() async throws {
        let first = Array(server.titles.prefix(2))
        _ = try await shownAlbums()
        try await Task.sleep(for: .milliseconds(20))
        try connection().libraryChanged()
        server.up = false
        do {
            _ = try await shownAlbums()
            XCTFail("Showed a list from before the change")
        } catch {}
        let songs = SongList(connection: try connection(), spoken: false)
        await songs.refresh(changes: 1)
        XCTAssertTrue(songs.failed)
        XCTAssertTrue(songs.songs.isEmpty)
        // Once the server has answered, the list counts again. It was the same, so it wasn't sent.
        server.up = true
        var shown = try await shownAlbums()
        XCTAssertEqual(shown, [first])
        XCTAssertEqual(server.answers, [200, 304])
        server.up = false
        shown = try await shownAlbums()
        XCTAssertEqual(shown, [first])
    }

    func testWhatIsGoneFromTheServerIsReported() async throws {
        _ = try await shownAlbums()
        server.gone = true
        do {
            _ = try await shownAlbums()
            XCTFail("Kept showing what is gone")
        } catch {
            XCTAssertEqual(error.serverStatus, 404)
        }
    }

    func testDoesNotWaitLongForAnAnswerThatIsOnlyNiceToHave() async {
        let quick = await within(.seconds(5)) { 1 }
        XCTAssertEqual(quick, 1)
        let slow = await within(.milliseconds(20)) {
            try await Task.sleep(for: .seconds(30))
            return 1
        }
        XCTAssertNil(slow)
    }

    func testKeepsOnlyWhatTheServerAllows() {
        func freshness(_ fields: [HTTPField.Name: String]) -> TimeInterval? {
            var response = HTTPResponse(status: .ok)
            for (name, value) in fields { response.headerFields[name] = value }
            return SavingTransport.freshness(response)
        }
        let picture = [HTTPField.Name.contentType: "image/jpeg", .eTag: "\"1\""]
        XCTAssertEqual(freshness(picture.merging([.cacheControl: "private, max-age=60"]) { $1 }), 60)
        XCTAssertNil(freshness(picture.merging([.cacheControl: "private, no-store"]) { $1 }))
        XCTAssertEqual(freshness([.contentType: "image/jpeg"]), 86400)
        XCTAssertNil(freshness([.contentType: "application/json"]))
        XCTAssertNil(freshness([.contentType: "application/json", .cacheControl: "private, no-cache"]))
        XCTAssertNil(freshness([.contentType: "audio/flac", .eTag: "\"1\"", .cacheControl: "max-age=60"]))
    }

    func testDropsWhatWasShownLongestAgo() throws {
        let answers = AnswerStore(folder: root, limit: 5000)
        for (age, name) in [(300.0, "/a"), (200, "/b"), (100, "/c")] {
            answers.store(SavedAnswer(path: name, tag: "1", type: "", checkedAt: Date(), fresh: 0, body: Data(count: 2000)))
            let file = root.appendingPathComponent(stableName(name)).path
            if FileManager.default.fileExists(atPath: file) {
                try FileManager.default.setAttributes([.modificationDate: Date().addingTimeInterval(-age)], ofItemAtPath: file)
            }
        }
        XCTAssertNil(answers.read("/a"))
        XCTAssertNotNil(answers.read("/b"))
        XCTAssertNotNil(answers.read("/c"))
        answers.close()
        answers.store(SavedAnswer(path: "/d", tag: "1", type: "", checkedAt: Date(), fresh: 0, body: Data()))
        XCTAssertNil(answers.read("/d"))
    }
}
