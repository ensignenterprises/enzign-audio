@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

final class UploadTests: XCTestCase {
    func testNamesFollowTheServersRules() {
        XCTAssertEqual(UploadNames.safe("01 Song.mp3"), "01 Song.mp3")
        XCTAssertEqual(UploadNames.safe("AC/DC: Live?.mp3"), "AC_DC_ Live_.mp3")
        XCTAssertEqual(UploadNames.safe(" ..hidden.mp3. "), "hidden.mp3")
        XCTAssertEqual(UploadNames.safe("con.mp3"), "_con.mp3")
        XCTAssertNil(UploadNames.safe(" .. "))
        let long = UploadNames.safe(String(repeating: "音", count: 100) + ".flac")
        XCTAssertEqual(long?.hasSuffix(".flac"), true)
        XCTAssertLessThanOrEqual(long?.utf8.count ?? .max, 200)
        XCTAssertEqual(UploadNames.fileExtension("Song.MP3"), ".mp3")
        XCTAssertEqual(UploadNames.fileExtension(".mp3"), "")
    }

    func testSendsEveryByteInOrder() async throws {
        let server = FakeUploads(size: 10)
        let done = try await send(server)
        XCTAssertTrue(done.completed)
        XCTAssertEqual(server.received, Data(0 ..< 10))
        XCTAssertFalse(server.cancelled)
    }

    func testResumesFromTheServersOffsetAfterALostResponse() async throws {
        let server = FakeUploads(size: 10)
        server.loseResponseAt = 4
        let done = try await send(server)
        XCTAssertTrue(done.completed)
        XCTAssertEqual(server.received, Data(0 ..< 10))
    }

    func testARefusedFileReportsWhyAndFreesTheUpload() async throws {
        let server = FakeUploads(size: 10)
        server.refusal = "This device can't play this kind of file, so it was not added"
        do {
            _ = try await send(server)
            XCTFail("expected a refusal")
        } catch {
            XCTAssertEqual(error.serverStatusError?.detail, server.refusal)
        }
        XCTAssertTrue(server.cancelled)
    }

    /** A library file stood in for the bytes until it changed. */
    func testSendsAgainWhatTheServerLetGoOf() async throws {
        let server = FakeUploads(size: 10)
        server.startOverOnComplete = true
        let done = try await send(server)
        XCTAssertTrue(done.completed)
        XCTAssertEqual(server.received, Data(0 ..< 10))
    }

    func testAnUnreadableFileFailsAtOnce() async throws {
        let server = FakeUploads(size: 20)
        let sender = ChunkSender(client: makeClient(server), pause: { _ in XCTFail("waited to try again") })
        do {
            _ = try await sender.send(
                BytesSource(bytes: Data(0 ..< 10)), .init(rootId: "r", fileName: "song.mp3", size: 20), chunkBytes: 20
            ) { _ in }
            XCTFail("sent a file that ended early")
        } catch {}
        XCTAssertTrue(server.cancelled)
    }

    private func send(_ server: FakeUploads) async throws -> Upload {
        let sender = ChunkSender(client: makeClient(server), pause: { _ in })
        return try await sender.send(
            BytesSource(bytes: Data(0 ..< 10)), .init(rootId: "r", fileName: "song.mp3", size: 10), chunkBytes: 4
        ) { _ in }
    }
}

private struct BytesSource: UploadSource {
    let bytes: Data
    var name: String { "song.mp3" }
    var size: Int64 { Int64(bytes.count) }
    func read(at offset: Int64, count: Int) async throws -> Data { bytes.dropFirst(Int(offset)).prefix(count) }
}

/** Keeps one upload the way the server does. */
private final class FakeUploads: ClientTransport, @unchecked Sendable {
    private let lock = NSLock()
    private let size: Int
    private var data = Data()
    private var completed = false
    private var wasCancelled = false
    var loseResponseAt: Int?
    var refusal: String?
    var startOverOnComplete = false

    init(size: Int) { self.size = size }

    var received: Data { lock.withLock { data } }
    var cancelled: Bool { lock.withLock { wasCancelled } }

    func send(_ request: HTTPRequest, body: HTTPBody?, baseURL _: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
        var sent = Data()
        if operationID == "appendUpload", let body { sent = try await Data(collecting: body, upTo: 1 << 20) }
        return try lock.withLock { try answer(operationID, request, sent) }
    }

    private func answer(_ operation: String, _ request: HTTPRequest, _ sent: Data) throws -> (HTTPResponse, HTTPBody?) {
        switch operation {
        case "createUpload": return reply(201)
        case "appendUpload":
            let offset = Int(request.headerFields[HTTPField.Name("Upload-Offset")!] ?? "")
            guard offset == data.count else { return reply(409) }
            data += sent
            if loseResponseAt == offset {
                loseResponseAt = nil
                throw URLError(.networkConnectionLost)
            }
            return reply(200)
        case "completeUpload":
            if let refusal { return json(400, #"{"type":"about:blank","title":"Bad Request","status":400,"detail":"\#(refusal)"}"#) }
            if startOverOnComplete {
                startOverOnComplete = false
                data = Data()
                return reply(409)
            }
            completed = true
            return reply(200)
        case "cancelUpload":
            wasCancelled = true
            return (HTTPResponse(status: .noContent), nil)
        default: return reply(200)
        }
    }

    private func reply(_ status: Int) -> (HTTPResponse, HTTPBody?) {
        json(status, """
        {"id":"u","rootId":"r","path":"song.mp3","size":\(size),"offset":\(data.count),
         "completed":\(completed),"expiresAt":"2026-12-24T00:00:00Z"}
        """)
    }

    private func json(_ status: Int, _ text: String) -> (HTTPResponse, HTTPBody?) {
        var response = HTTPResponse(status: .init(code: status))
        response.headerFields[.contentType] = status >= 400 ? "application/problem+json" : "application/json"
        return (response, HTTPBody(text))
    }
}
