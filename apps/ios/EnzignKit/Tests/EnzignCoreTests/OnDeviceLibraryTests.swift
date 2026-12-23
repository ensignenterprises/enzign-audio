@testable import EnzignCore
import Foundation
import XCTest

@MainActor
final class OnDeviceLibraryTests: XCTestCase {
    private let homeLink = "enzign-audio://pair?addr=https%3A%2F%2F192.168.1.20%3A8443&pin=\(testPin)&id=p1&code=c1"

    private func model(
        _ engine: FakeEngine, store: MemoryStore = MemoryStore(), settings: MemoryKeyValues = MemoryKeyValues(),
        networking: FakeNetworking = FakeNetworking(), auth: Authentication = Authentication()
    ) async -> PairingModel {
        let pairing = PairingModel(
            credentials: store, settings: settings,
            redeemer: FakeRedeemer { _ in try PairingRecord(lan: homeLAN()) },
            adminAuthentication: auth, engine: engine
        ) { record, id, revoked in
            DeviceConnection(record: record, pairingID: id, networking: networking, unauthorized: revoked)
        }
        pairing.restore()
        while case .restoring = pairing.state { await Task.yield() }
        return pairing
    }

    func testOpensWithoutAServerAndAgainAfterARestart() async throws {
        let engine = FakeEngine(), store = MemoryStore(), settings = MemoryKeyValues()
        let first = await model(engine, store: store, settings: settings)
        try await first.openOnDevice()
        XCTAssertEqual(first.connection?.onDevice, true)
        // The credential changes at every start, so nothing secret is saved.
        XCTAssertTrue(store.records.isEmpty)

        let restarted = await model(engine, store: store, settings: settings)
        XCTAssertEqual(restarted.connection?.onDevice, true)
        XCTAssertEqual(restarted.entries, first.entries)
        XCTAssertEqual(restarted.connection?.storageKey, first.connection?.storageKey)
        try await restarted.openOnDevice()
        XCTAssertEqual(restarted.entries.count, 1)
    }

    func testSwitchesToAServerAndBackWithoutAScreenLock() async throws {
        let engine = FakeEngine(), auth = Authentication()
        let pairing = await model(engine, auth: auth)
        try await pairing.openOnDevice()
        try await pairing.pair(homeLink, deviceName: "iPhone")
        XCTAssertEqual(pairing.connection?.onDevice, false)
        await pairing.engineIdle()
        XCTAssertFalse(engine.running, "the engine stops when another library opens")
        let local = try XCTUnwrap(pairing.entries.first(where: \.onDevice))
        try await pairing.switchTo(local.id)
        XCTAssertEqual(pairing.connection?.onDevice, true)
        XCTAssertTrue(engine.running)
        XCTAssertEqual(auth.attempts, 0)
    }

    func testAFailedStartKeepsTheLibraryAndCanBeRetried() async throws {
        let engine = FakeEngine(), settings = MemoryKeyValues()
        try await model(engine, settings: settings).openOnDevice()
        engine.close()
        engine.broken = true
        let restarted = await model(engine, settings: settings)
        guard case .unpaired(.onDevice) = restarted.state else { return XCTFail("\(restarted.state)") }
        XCTAssertEqual(restarted.entries.count, 1)
        engine.broken = false
        try await restarted.openOnDevice()
        XCTAssertEqual(restarted.connection?.onDevice, true)
        XCTAssertEqual(engine.deletions, 0)
    }

    func testAFailedFirstStartLeavesNothingBehind() async {
        let engine = FakeEngine()
        engine.broken = true
        let pairing = await model(engine)
        do {
            try await pairing.openOnDevice()
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .onDevice)
        }
        XCTAssertTrue(pairing.entries.isEmpty)
        XCTAssertEqual(engine.deletions, 0)
    }

    func testRemovingItDeletesItsFiles() async throws {
        let engine = FakeEngine()
        let pairing = await model(engine)
        try await pairing.openOnDevice()
        try pairing.remove(try XCTUnwrap(pairing.activeID))
        XCTAssertNil(pairing.connection)
        await pairing.engineIdle()
        guard case .unpaired(nil) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertTrue(pairing.entries.isEmpty)
        XCTAssertEqual(engine.deletions, 1)
    }

    func testAFailedDeletionKeepsItListed() async throws {
        let engine = FakeEngine()
        let pairing = await model(engine)
        try await pairing.openOnDevice()
        engine.stuck = true
        try pairing.remove(try XCTUnwrap(pairing.activeID))
        await pairing.engineIdle()
        guard case .unpaired(.onDevice) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertEqual(pairing.entries.count, 1)
        try await pairing.openOnDevice()
        XCTAssertEqual(pairing.connection?.onDevice, true)
    }

    func testReopeningWaitsForTheDeletion() async throws {
        let engine = FakeEngine()
        let pairing = await model(engine)
        try await pairing.openOnDevice()
        let old = pairing.connection?.storageKey
        try pairing.remove(try XCTUnwrap(pairing.activeID))
        do {
            try await pairing.openOnDevice()
            XCTFail("opened during the deletion")
        } catch { XCTAssertEqual(error, .busy) }
        await pairing.engineIdle()
        try await pairing.openOnDevice()
        XCTAssertNotEqual(pairing.connection?.storageKey, old, "a new library must not find the old queue and recents")
        XCTAssertEqual(engine.deletions, 1)
        XCTAssertTrue(engine.running, "the deletion must not close the library opened after it")
    }

    func testATakenPortReopensTheLibrary() async throws {
        let engine = FakeEngine()
        let pairing = await model(engine)
        try await pairing.openOnDevice()
        let before = pairing.connection
        engine.portTaken = true
        pairing.resumeOnDevice()
        for _ in 0 ..< 200 where pairing.connection == nil || pairing.connection === before {
            try await Task.sleep(for: .milliseconds(5))
        }
        XCTAssertEqual(pairing.connection?.onDevice, true)
        XCTAssertNotEqual(pairing.connection?.record.lan?.address, before?.record.lan?.address)
        XCTAssertEqual(engine.deletions, 0)
    }

    func testARefusedRequestNeverRemovesIt() async throws {
        let engine = FakeEngine(), networking = FakeNetworking()
        networking.home.respond = { _ in (401, "{}") }
        let pairing = await model(engine, networking: networking)
        try await pairing.openOnDevice()
        _ = try? await pairing.connection?.client.listLibraryAlbums().ok
        for _ in 0 ..< 50 { await Task.yield() }
        XCTAssertEqual(pairing.entries.count, 1)
        XCTAssertEqual(engine.deletions, 0)
    }

    func testReturningToTheForegroundListensAgain() async throws {
        let engine = FakeEngine()
        let pairing = await model(engine)
        pairing.resumeOnDevice()
        try await pairing.openOnDevice()
        pairing.resumeOnDevice()
        for _ in 0 ..< 200 where engine.resumes == 0 { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertEqual(engine.resumes, 1)
    }
}

/** Hands out a new address at every start, as the Go engine does. */
private final class FakeEngine: LocalEngine, @unchecked Sendable {
    private let lock = NSLock()
    private var starts = 0
    private var _running = false
    private var _broken = false
    private var _deletions = 0
    private var _resumes = 0
    private var _portTaken = false
    private var _stuck = false

    var running: Bool { lock.withLock { _running } }
    var deletions: Int { lock.withLock { _deletions } }
    var resumes: Int { lock.withLock { _resumes } }
    var portTaken: Bool {
        get { lock.withLock { _portTaken } }
        set { lock.withLock { _portTaken = newValue } }
    }
    var stuck: Bool {
        get { lock.withLock { _stuck } }
        set { lock.withLock { _stuck = newValue } }
    }
    var broken: Bool {
        get { lock.withLock { _broken } }
        set { lock.withLock { _broken = newValue } }
    }

    func open() throws -> LANConnection {
        try lock.withLock {
            if _broken { throw NetworkDown() }
            if !_running { starts += 1 }
            _running = true
            return homeLAN("https://127.0.0.1:\(5000 + starts)")
        }
    }

    func resume() -> Bool {
        lock.withLock {
            _resumes += 1
            return !_portTaken
        }
    }

    func sweep() {}
    func close() { lock.withLock { _running = false } }
    func deleteLibrary() throws {
        close()
        try lock.withLock {
            if _stuck { throw NetworkDown() }
            _deletions += 1
        }
    }
}
