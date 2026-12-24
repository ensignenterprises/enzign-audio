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
        case "/library/albums/a":
            text = #"{"album":{"id":"a","title":"Album","artist":"Someone","trackCount":2,"hasCover":true},"tracks":["#
                + album.map(track).joined(separator: ",") + "]}"
        case "/me/playlists/p":
            let items = ["two", "three"].map { #"{"id":"i\#($0)","trackId":"\#($0)","addedAt":"\#(time)","track":\#(track($0))}"# }
            text = #"{"playlist":{"id":"p","name":"List","itemCount":2,"createdAt":"\#(time)","updatedAt":"\#(time)"},"items":["#
                + items.joined(separator: ",") + "]}"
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
        guard let bytes = audio[download.track.id] else {
            return download.begin(status: 404, tag: nil, type: nil, length: nil) ?? .tryAgain
        }
        let start = Int(download.headers["Range"]?.dropFirst(6).dropLast() ?? "0") ?? 0
        let rest = bytes.dropFirst(start)
        if let outcome = download.begin(
            status: start > 0 ? 206 : 200, tag: "\"v1\"", type: "audio/flac", length: Int64(rest.count)
        ) { return outcome }
        do {
            if breakNext {
                breakNext = false
                try download.append(rest.prefix(400))
                return download.interrupted()
            }
            try download.append(Data(rest))
        } catch { return download.interrupted() }
        received(download.written)
        return download.finish()
    }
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
