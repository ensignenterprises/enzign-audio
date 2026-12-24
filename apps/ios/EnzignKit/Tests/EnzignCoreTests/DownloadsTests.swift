import EnzignAPI
@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

/** A server with one album, one playlist and three tracks, which can go away. */
private final class MusicServer: ClientTransport, AudioFetching, @unchecked Sendable {
    private let lock = NSLock()
    private var _asked: [[String: String]] = []
    var album = ["one", "two"]
    var audio = ["one", "two", "three"].reduce(into: [String: Data]()) { $0[$1] = Data(repeating: UInt8($1.count), count: 1000) }
    var online = true
    var breakNext = false
    /** A track the server answers 500 for, and one whose answer always breaks off. */
    var failing: String?
    var breaking: String?
    var albumMoved = false
    var wrongRange = false
    var unknownLength = false
    /** Holds an answer open after its first bytes until the download is cancelled. */
    var stalls = false

    /** The headers of each audio request. */
    var asked: [[String: String]] { lock.withLock { _asked } }

    private func track(_ id: String) -> String {
        """
        {"id":"\(id)","title":"Song \(id)","durationMs":1000,"codec":"flac","hasCover":false,"chapters":[],
         "mediaUrl":"/api/v1/media/tracks/\(id)","albumId":"a"}
        """
    }

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL _: URL, operationID _: String) async throws -> (HTTPResponse, HTTPBody?) {
        guard online else { throw URLError(.cannotConnectToHost) }
        let time = "2026-12-24T00:00:00.123456Z"
        var type = "application/json"
        var status = 200
        var text = ""
        switch request.path {
        case "/library/albums/a" where !albumMoved:
            text = #"{"album":{"id":"a","title":"Album","artist":"Someone","trackCount":2,"hasCover":true},"tracks":["#
                + album.map(track).joined(separator: ",") + "]}"
        case "/me/playlists/p":
            let items = ["two", "three"].map { #"{"id":"i\#($0)","trackId":"\#($0)","addedAt":"\#(time)","track":\#(track($0))}"# }
            text = #"{"playlist":{"id":"p","name":"List","itemCount":2,"createdAt":"\#(time)","updatedAt":"\#(time)"},"items":["#
                + items.joined(separator: ",") + "]}"
        case "/system/health":
            text = #"{"status":"ok"}"#
        case let path? where path.hasPrefix("/library/covers/"):
            type = "image/jpeg"
            text = "picture"
        default:
            status = 404
            text = "{}"
        }
        var response = HTTPResponse(status: .init(code: status))
        response.headerFields[.contentType] = type
        return (response, HTTPBody(text))
    }

    func fetch(_ download: UnfinishedDownload, received: @escaping @Sendable (Int64) -> Void) async -> Fetched {
        lock.withLock { _asked.append(download.headers) }
        guard online else { return download.interrupted() }
        let id = download.track.id
        guard let bytes = audio[id], id != failing else {
            let status = id == failing ? 500 : 404
            return download.begin(AudioAnswer(status: status, tag: nil, type: nil, contentRange: nil, length: nil)) ?? .offline
        }
        let start = Int(download.headers["Range"]?.dropFirst(6).dropLast() ?? "0") ?? 0
        let rest = bytes.dropFirst(start)
        if let outcome = download.begin(AudioAnswer(
            status: start > 0 ? 206 : 200, tag: unknownLength ? nil : "\"v1\"", type: "audio/flac",
            contentRange: start > 0 ? "bytes \(wrongRange ? start + 1 : start)-999/1000" : nil,
            length: unknownLength ? nil : Int64(rest.count)
        )) { return outcome }
        do {
            if breakNext || id == breaking {
                breakNext = false
                if id != breaking { try download.append(rest.prefix(400)) }
                return download.interrupted()
            }
            if stalls {
                try download.append(rest.prefix(400))
                received(download.written)
                while !Task.isCancelled { try? await Task.sleep(nanoseconds: 1_000_000) }
                return download.interrupted()
            }
            try download.append(Data(rest))
        } catch { return download.interrupted() }
        received(download.written)
        return download.finish()
    }
}

/** Gives each value once, then nil. */
private final class Countdown: @unchecked Sendable {
    private let lock = NSLock()
    private var values: [Int64]
    init(_ values: [Int64]) { self.values = values }
    var next: Int64? { lock.withLock { values.isEmpty ? nil : values.removeFirst() } }
}

@MainActor
final class DownloadsTests: XCTestCase {
    private let server = MusicServer()
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private var metered = false

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    private func folder() -> DownloadFolder { DownloadFolder(root.appendingPathComponent("pairing")) }

    private func client(_ folder: DownloadFolder) -> Client { makeClient(SavedAnswers(server: server, folder: folder)) }

    private func downloads(_ folder: DownloadFolder) -> Downloads {
        Downloads(folder: folder, client: client(folder), fetcher: server, patience: .milliseconds(5)) { [unowned self] in metered }
    }

    private func settle(_ message: String = "", until ready: () -> Bool) async {
        // Generous, because a busy machine can stall for seconds.
        let deadline = Date(timeIntervalSinceNow: 20)
        while !ready(), Date() < deadline { try? await Task.sleep(nanoseconds: 1_000_000) }
        XCTAssertTrue(ready(), message)
    }

    private func path(_ id: String) -> String { MediaFormats.path("/api/v1/media/tracks/" + id) }

    func testADownloadedAlbumOpensAndPlaysWithoutTheServer() async throws {
        let first = downloads(folder())
        let added = await first.add(.album, "a")
        XCTAssertTrue(added)
        await settle { first.library.progress("album/a")?.finished == true }
        XCTAssertEqual(first.library.progress("album/a")?.label, "Downloaded")
        XCTAssertEqual(first.library.bytes, 2000)
        server.online = false

        // A new start of the app, still offline.
        let folder = folder()
        let media = try XCTUnwrap(folder.media(path("one")))
        XCTAssertEqual(try Data(contentsOf: media.file), server.audio["one"])
        XCTAssertEqual(media.track.type, "audio/flac")
        XCTAssertNil(folder.media(MediaFormats.path("/api/v1/media/tracks/one", cleanVoice: true)))
        XCTAssertNil(folder.media(MediaFormats.path("/api/v1/media/tracks/one", converted: true)))
        let detail = try await client(folder).getLibraryAlbum(path: .init(albumId: "a")).ok.body.json
        XCTAssertEqual(detail.tracks.map(\.id), ["one", "two"])
        let cover = try await client(folder).getLibraryCover(path: .init(kind: .album, itemId: "a")).ok.body.jpeg
        let picture = try await Data(collecting: cover, upTo: 100)
        XCTAssertEqual(String(decoding: picture, as: UTF8.self), "picture")
        let unknown = try? await client(folder).getLibraryAlbum(path: .init(albumId: "b")).ok
        XCTAssertNil(unknown)
    }

    func testAPlaylistOpensWithoutTheServerWithItsDates() async throws {
        let downloads = downloads(folder())
        _ = await downloads.add(.playlist, "p")
        await settle { downloads.library.progress("playlist/p")?.finished == true }
        server.online = false
        let detail = try await client(folder()).getPlaylist(path: .init(playlistId: "p")).ok.body.json
        XCTAssertEqual(detail.items.map(\.trackId), ["two", "three"])
    }

    func testABrokenDownloadGoesOnWhereItStopped() async {
        server.breakNext = true
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.library.progress("album/a")?.finished == true }
        XCTAssertEqual(server.asked[0], [:])
        XCTAssertEqual(server.asked[1], ["Range": "bytes=400-", "If-Range": "\"v1\""])
        XCTAssertEqual(folder().media(path("one")).flatMap { try? Data(contentsOf: $0.file) }, server.audio["one"])
    }

    func testAnUnfinishedDownloadGoesOnAfterARestart() async {
        server.breakNext = true
        let first = downloads(folder())
        _ = await first.add(.album, "a")
        await settle { self.server.asked.count == 1 && first.hold != nil || self.server.asked.count > 1 }
        first.close()
        let asked = server.asked.count
        let next = downloads(folder())
        await next.start()
        await settle { next.library.progress("album/a")?.finished == true }
        if asked == 1 { XCTAssertEqual(server.asked[1]["Range"], "bytes=400-") }
        XCTAssertEqual(folder().media(path("one")).flatMap { try? Data(contentsOf: $0.file) }, server.audio["one"])
    }

    func testRemovingKeepsOnlyWhatAnotherDownloadNeeds() async {
        let folder = folder()
        let downloads = downloads(folder)
        _ = await downloads.add(.album, "a")
        _ = await downloads.add(.playlist, "p")
        await settle { downloads.library.tracks.count == 3 && downloads.library.nextWaiting(skipping: []) == nil }
        await downloads.remove("album/a")
        XCTAssertEqual(Set(downloads.library.tracks.keys), ["two", "three"])
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.audio("one").path))
        XCTAssertNotNil(folder.media(path("two")))
    }

    func testAChangedAlbumIsBroughtUpToDateOnTheNextStart() async {
        let first = downloads(folder())
        _ = await first.add(.album, "a")
        await settle { first.library.progress("album/a")?.finished == true }
        server.album = ["two", "three"]
        let folder = folder()
        let next = downloads(folder)
        await next.start()
        await settle { Set(next.library.tracks.keys) == ["two", "three"] && next.library.progress("album/a")?.finished == true }
        XCTAssertNil(folder.media(path("one")))
        XCTAssertNotNil(folder.media(path("three")))
    }

    func testWaitsForWifiUnlessMobileDataIsAllowed() async {
        metered = true
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.hold == .mobileData }
        XCTAssertEqual(server.asked.count, 0)
        await downloads.useMobileData(true)
        await settle { downloads.library.progress("album/a")?.finished == true }
        XCTAssertNil(downloads.hold)
    }

    func testATrackTheServerLostDoesNotBlockTheRest() async {
        server.audio["one"] = nil
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.library.progress("album/a")?.finished == true }
        XCTAssertEqual(downloads.library.progress("album/a")?.label, "1 of 2 downloaded; the server no longer has the rest")
    }

    func testATrackTheServerCannotSendIsSetAsideAndTriedLater() async {
        server.failing = "one"
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.hold == .serverTrouble }
        XCTAssertEqual(downloads.library.tracks["two"]?.state, .done)
        server.failing = nil
        downloads.networkChanged()
        await settle { downloads.library.progress("album/a")?.finished == true }
    }

    func testATrackThatKeepsBreakingDoesNotBlockTheRest() async {
        server.breaking = "one"
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.hold == .serverTrouble }
        XCTAssertEqual(downloads.library.tracks["two"]?.state, .done)
    }

    func testAMissingTrackIsTriedAgainWhenTheServerListsIt() async {
        let bytes = server.audio.removeValue(forKey: "one")
        let first = downloads(folder())
        _ = await first.add(.album, "a")
        await settle { first.library.progress("album/a")?.finished == true }
        XCTAssertEqual(first.library.tracks["one"]?.state, .missing)
        server.audio["one"] = bytes
        let next = downloads(folder())
        await next.start()
        await settle { next.library.progress("album/a")?.done == 2 }
    }

    func testAConversionStopsBeforeTheDeviceIsFull() async throws {
        server.unknownLength = true
        server.audio["one"] = Data(count: 20 << 20)
        let space = Countdown([UnfinishedDownload.spareBytes + 10])
        let folder = DownloadFolder(root.appendingPathComponent("pairing")) { space.next ?? UnfinishedDownload.spareBytes - 1 }
        let downloads = downloads(folder)
        _ = await downloads.add(.album, "a")
        await settle { downloads.hold == .noSpace }
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.unfinished("one").path))
    }

    func testTurningMobileDataOffStopsTheTrackThatIsArriving() async {
        metered = true
        server.stalls = true
        let downloads = downloads(folder())
        await downloads.useMobileData(true)
        _ = await downloads.add(.album, "a")
        await settle { downloads.received == 400 }
        await downloads.useMobileData(false)
        await settle { downloads.hold == .mobileData }
        server.stalls = false
        await downloads.useMobileData(true)
        await settle { downloads.library.progress("album/a")?.finished == true }
        XCTAssertEqual(folder().media(path("one")).flatMap { try? Data(contentsOf: $0.file) }, server.audio["one"])
    }

    func testADownloadedAlbumStillOpensAfterTheServerMovedIt() async throws {
        let folder = folder()
        let downloads = downloads(folder)
        _ = await downloads.add(.album, "a")
        await settle { downloads.library.progress("album/a")?.finished == true }
        server.albumMoved = true
        let detail = try await client(folder).getLibraryAlbum(path: .init(albumId: "a")).ok.body.json
        XCTAssertEqual(detail.tracks.count, 2)
        await downloads.remove("album/a")
        XCTAssertFalse(folder.hasAnswer("/library/albums/a"))
        XCTAssertFalse(folder.hasAnswer("/library/covers/album/a"))
    }

    func testARangeThatStartsElsewhereIsNotAppended() async {
        server.breakNext = true
        server.wrongRange = true
        let downloads = downloads(folder())
        _ = await downloads.add(.album, "a")
        await settle { downloads.library.progress("album/a")?.finished == true }
        XCTAssertEqual(folder().media(path("one")).flatMap { try? Data(contentsOf: $0.file) }, server.audio["one"])
    }

    func testAnIndexThatCannotBeReadIsLeftAlone() async throws {
        // Reading a folder fails the way a failing disk does.
        let place = root.appendingPathComponent("pairing")
        try FileManager.default.createDirectory(at: place.appendingPathComponent("index.json/x"), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: place.appendingPathComponent("audio"), withIntermediateDirectories: true)
        let kept = place.appendingPathComponent("audio/kept")
        try Data([1]).write(to: kept)
        let downloads = downloads(folder())
        await downloads.start()
        let added = await downloads.add(.album, "a")
        XCTAssertFalse(added)
        XCTAssertTrue(FileManager.default.fileExists(atPath: kept.path))
    }

    func testAnOlderDownloadOfTheSameFileCannotWriteIntoIt() throws {
        let folder = folder()
        let track = SavedTrack(id: "one", title: "", path: path("one"))
        let answer = AudioAnswer(status: 200, tag: "v", type: "audio/flac", contentRange: nil, length: 4)
        let old = UnfinishedDownload(track: track, folder: folder)
        XCTAssertNil(old.begin(answer))
        try old.append(Data([1, 1]))
        let new = UnfinishedDownload(track: track, folder: folder)
        XCTAssertEqual(new.headers["Range"], "bytes=2-")
        XCTAssertThrowsError(try old.append(Data([9, 9])))
        XCTAssertNil(new.begin(AudioAnswer(status: 206, tag: "v", type: "audio/flac", contentRange: "bytes 2-3/4", length: 2)))
        try new.append(Data([2, 2]))
        XCTAssertEqual(old.finish(), .broken(progressed: false))
        guard case .done = new.finish() else { return XCTFail("not done") }
        XCTAssertEqual(try Data(contentsOf: folder.audio("one")), Data([1, 1, 2, 2]))
    }

    func testWithoutAServerItKeepsWaitingForTheConnection() async {
        let downloads = downloads(folder())
        server.stalls = true
        _ = await downloads.add(.album, "a")
        await settle { downloads.received == 400 }
        server.online = false
        server.stalls = false
        await downloads.useMobileData(true)
        metered = true
        await downloads.useMobileData(false)
        metered = false
        downloads.networkChanged()
        await settle { downloads.hold == .noConnection }
        // Long enough for several tries at each track.
        for _ in 0..<300 {
            XCTAssertNotEqual(downloads.hold, .serverTrouble)
            try? await Task.sleep(nanoseconds: 1_000_000)
        }
        server.online = true
        downloads.networkChanged()
        await settle { downloads.library.progress("album/a")?.finished == true }
    }

    func testATrackThatDoesNotFitIsFetchedOnceAndLetsOthersGoFirst() async {
        server.unknownLength = true
        server.audio["one"] = Data(count: 40 << 20)
        let place = root.appendingPathComponent("pairing")
        // Room for about 20 MB and the small track.
        let folder = DownloadFolder(place) {
            let files = FileManager.default.enumerator(atPath: place.path)?.allObjects as? [String] ?? []
            let used = files.reduce(Int64(0)) { sum, name in
                var isFolder: ObjCBool = false
                let path = place.appendingPathComponent(name).path
                _ = FileManager.default.fileExists(atPath: path, isDirectory: &isFolder)
                return isFolder.boolValue ? sum : sum + DownloadFolder.size(URL(fileURLWithPath: path))
            }
            return UnfinishedDownload.spareBytes + (20 << 20) - used
        }
        let downloads = downloads(folder)
        _ = await downloads.add(.album, "a")
        await settle { downloads.hold == .noSpace && downloads.library.tracks["two"]?.state == .done }
        let asked = server.asked.count
        downloads.networkChanged()
        try? await Task.sleep(nanoseconds: 100_000_000)
        await settle { downloads.hold == .noSpace }
        XCTAssertEqual(server.asked.count, asked)
    }

    func testAnswersNoDownloadNeedsAreSwept() async throws {
        let folder = folder()
        let answers = root.appendingPathComponent("pairing/answers")
        try FileManager.default.createDirectory(at: answers, withIntermediateDirectories: true)
        try Data([1]).write(to: answers.appendingPathComponent("old"))
        let downloads = downloads(folder)
        _ = await downloads.add(.album, "a")
        await downloads.start()
        XCTAssertFalse(FileManager.default.fileExists(atPath: answers.appendingPathComponent("old").path))
        XCTAssertTrue(folder.hasAnswer("/library/albums/a"))
        XCTAssertTrue(folder.hasAnswer("/library/covers/album/a"))
        // A cover that arrives after its download was removed is not kept.
        await downloads.remove("album/a")
        try folder.saveAnswer(Data([1]), for: "/library/covers/album/a")
        XCTAssertFalse(folder.hasAnswer("/library/covers/album/a"))
    }

    func testGoesOnOnceTheServerIsBack() async {
        let downloads = downloads(folder())
        server.breakNext = true
        _ = await downloads.add(.album, "a")
        server.online = false
        await settle { downloads.hold == .noConnection || downloads.library.progress("album/a")?.finished == true }
        server.online = true
        downloads.networkChanged()
        await settle { downloads.library.progress("album/a")?.finished == true }
        let unknown = await downloads.add(.album, "unknown")
        XCTAssertFalse(unknown)
    }

    func testAForgottenPairingLosesItsDownloads() throws {
        let place = DownloadPlace(root: root)
        let (kept, gone, stray) = (UUID(), UUID(), UUID())
        for id in [kept, gone, stray] {
            try FileManager.default.createDirectory(at: place.folder(id), withIntermediateDirectories: true)
        }
        place.remove(gone)
        place.sweep(keeping: [kept])
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: root.path), [kept.uuidString])
    }
}
