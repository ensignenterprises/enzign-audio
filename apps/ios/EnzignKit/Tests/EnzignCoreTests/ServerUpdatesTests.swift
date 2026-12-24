@testable import EnzignCore
import Foundation
import XCTest

/** Offers a version. Once asked to install it, plays [script], and then repeats its last answer. */
private final class Script: @unchecked Sendable {
    private let lock = NSLock()
    private var script: [String?]
    private var installs = 0

    init(_ script: [String?]) { self.script = script }

    var installed: Int { lock.withLock { installs } }

    func answer(install: Bool) throws -> (Int, String) {
        try lock.withLock {
            if install {
                installs += 1
                return (202, Self.json("installing", #""version":"0.2.0-dev.2","step":"downloading""#))
            }
            if installs == 0 { return (200, Self.json("available", #""version":"0.2.0-dev.2""#)) }
            let next = script.count > 1 ? script.removeFirst() : script[0]
            guard let next else { throw NetworkDown() }
            return (200, next)
        }
    }

    static func json(_ state: String, _ more: String = "") -> String {
        #"{"state":"\#(state)","currentVersion":"0.2.0-dev.1"\#(more.isEmpty ? "" : "," + more)}"#
    }

    static func last(_ outcome: String) -> String {
        #""last":{"version":"0.2.0-dev.2","outcome":"\#(outcome)","finishedAt":"2026-01-01T00:00:00Z"}"#
    }
}

@MainActor
final class ServerUpdatesTests: XCTestCase {
    private func updates(_ script: Script) -> ServerUpdates {
        let transport = FakeTransport { try script.answer(install: $0.method == .post) }
        return ServerUpdates(client: makeClient(transport), busyWait: .milliseconds(1))
    }

    private func wait(_ updates: ServerUpdates, until done: (ServerUpdates) -> Bool) async throws {
        for _ in 0..<5000 where !done(updates) { try await Task.sleep(for: .milliseconds(1)) }
        XCTAssertTrue(done(updates), updates.headline)
    }

    func testFollowsAnInstallThroughTheRestart() async throws {
        let script = Script([
            Script.json("installing", #""step":"backing-up""#), nil, nil, Script.json("current", Script.last("installed")),
        ])
        let updates = updates(script)
        let following = Task { await updates.follow() }
        defer { following.cancel() }
        try await wait(updates) { $0.offer == "0.2.0-dev.2" }
        await updates.install()
        try await wait(updates) { !$0.busy && $0.answering }
        XCTAssertEqual(script.installed, 1)
        XCTAssertEqual(updates.headline, "Your server is up to date.")
        XCTAssertNil(updates.setback)
    }

    func testDoesNotPushAVersionThatFailed() async throws {
        let script = Script([Script.json("available", #""version":"0.2.0-dev.2","# + Script.last("rolled-back"))])
        let updates = updates(script)
        let following = Task { await updates.follow() }
        defer { following.cancel() }
        try await wait(updates) { $0.offer != nil }
        XCTAssertFalse(updates.offerFailed)
        await updates.install()
        try await wait(updates) { $0.offerFailed }
        XCTAssertTrue(try XCTUnwrap(updates.setback).contains("went back"))
    }

    func testAsksOftenOnlyWhileAnUpdateRuns() async throws {
        let away = ServerUpdates(client: makeClient(FakeTransport { _ in throw NetworkDown() }))
        await away.check()
        XCTAssertFalse(away.answering)
        XCTAssertEqual(away.wait(unclear: 1), .seconds(60))
        XCTAssertEqual(away.wait(unclear: 3), .seconds(240))
        XCTAssertEqual(away.wait(unclear: 50), .seconds(3600))

        let script = Script([nil])
        let updates = updates(script)
        let following = Task { await updates.follow() }
        try await wait(updates) { $0.offer != nil }
        XCTAssertEqual(updates.wait(unclear: 0), .seconds(3600))
        await updates.install()
        try await wait(updates) { $0.installing && !$0.answering }
        following.cancel()
        XCTAssertEqual(updates.wait(unclear: 300), .milliseconds(1))
        XCTAssertEqual(updates.wait(unclear: 301), .seconds(3600))
    }

    func testKnowsAServerWithoutUpdates() async throws {
        for (status, body) in [(404, "{}"), (200, Script.json("off"))] {
            let transport = FakeTransport { _ in (status, body) }
            let updates = ServerUpdates(client: makeClient(transport))
            await updates.check()
            // A check is answered with 202, so read the status the way following does.
            let following = Task { await updates.follow() }
            try await wait(updates) { !$0.supported || $0.update != nil }
            following.cancel()
            XCTAssertEqual(updates.headline, "This server can’t update itself yet.")
        }
    }
}
