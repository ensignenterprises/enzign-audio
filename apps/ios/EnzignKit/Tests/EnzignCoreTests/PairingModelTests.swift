@testable import EnzignCore
import Foundation
import XCTest

private struct FakeRedeemer: Redeeming {
    var result: @Sendable (PairingCode) throws -> PairingRecord

    func redeem(_ code: PairingCode, deviceName _: String, now _: Date) async throws -> PairingRecord {
        try result(code)
    }
}

@MainActor
final class PairingModelTests: XCTestCase {
    private let homeLink = "enzign-audio://pair?addr=https%3A%2F%2F192.168.1.20%3A8443&pin=\(testPin)&id=p1&code=c1"

    private func model(
        store: MemoryStore = MemoryStore(),
        networking: FakeNetworking = FakeNetworking(),
        redeem: @escaping @Sendable (PairingCode) throws -> PairingRecord = { _ in try PairingRecord(lan: homeLAN()) }
    ) -> PairingModel {
        PairingModel(store: store, redeemer: FakeRedeemer(result: redeem), approvalPoll: 0.01) { record, revoked in
            DeviceConnection(record: record, networking: networking, unauthorized: revoked)
        }
    }

    func testRestoresSavedPairing() throws {
        let store = MemoryStore()
        store.record = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store)
        pairing.restore()
        XCTAssertNotNil(pairing.connection)
    }

    func testUnreadableStorageAsksToPairAgain() {
        let store = MemoryStore()
        store.failReads = true
        let pairing = model(store: store)
        pairing.restore()
        guard case .unpaired(.storage) = pairing.state else { return XCTFail("\(pairing.state)") }
        pairing.forgetUnreadable()
        guard case .unpaired(nil) = pairing.state else { return XCTFail("\(pairing.state)") }
    }

    func testPairsAndSaves() async throws {
        let store = MemoryStore()
        let pairing = model(store: store)
        pairing.restore()
        try await pairing.pair(homeLink, deviceName: "iPhone")
        XCTAssertNotNil(pairing.connection)
        XCTAssertNotNil(store.record)
    }

    func testInvalidCodeFails() async {
        let pairing = model()
        pairing.restore()
        do {
            try await pairing.pair("not a link", deviceName: "iPhone")
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .invalidCode)
        }
    }

    func testRefusalCarriesServerDetail() async {
        let pairing = model { _ in throw ServerStatusError(status: 410, detail: "Code expired") }
        pairing.restore()
        do {
            try await pairing.pair(homeLink, deviceName: "iPhone")
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .rejected("Code expired"))
        }
    }

    func testPendingDeviceWaitsThenConnects() async throws {
        let networking = FakeNetworking()
        let approved = LockedFlag()
        networking.loopback.respond = { _ in approved.value ? (200, #"{"status":"ok"}"#) : (403, "{}") }
        let store = MemoryStore()
        let pairing = model(store: store, networking: networking) { _ in
            try PairingRecord(
                remote: RemoteConnection(address: "server", deviceKey: "key"),
                pending: PendingApproval(fingerprint: "AB12", since: Date())
            )
        }
        pairing.restore()
        try await pairing.pair("enzign-audio://pair?addr=invite&code=c1", deviceName: "iPhone")
        guard case let .awaitingApproval(_, fingerprint) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertEqual(fingerprint, "AB12")
        approved.value = true
        for _ in 0..<200 where pairing.connection == nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTAssertNotNil(pairing.connection)
        XCTAssertEqual(store.record?.approved, true)
    }

    func testRestoredDeviceApprovedLongAgoConnects() async throws {
        let networking = FakeNetworking()
        let store = MemoryStore()
        store.record = try PairingRecord(
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
        )
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        for _ in 0..<200 where pairing.connection == nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTAssertNotNil(pairing.connection)
        XCTAssertEqual(store.record?.approved, true)
    }

    func testExpiredPendingDeviceIsDropped() async throws {
        let networking = FakeNetworking()
        networking.loopback.respond = { _ in throw NetworkDown() }
        let store = MemoryStore()
        store.record = try PairingRecord(
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
        )
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        for _ in 0..<200 {
            if case .unpaired = pairing.state { break }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        guard case .unpaired(.notApproved) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertNil(store.record)
    }

    func testForgottenConnectionIsReleased() throws {
        let store = MemoryStore()
        store.record = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store)
        pairing.restore()
        weak var released = pairing.connection
        XCTAssertNotNil(released)
        try pairing.forget()
        XCTAssertNil(released)
    }

    func testRevocationUnpairs() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { _ in (401, "{}") }
        let store = MemoryStore()
        store.record = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        _ = try? await pairing.connection?.client.getHealth()
        for _ in 0..<100 where pairing.connection != nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        guard case .unpaired(.revoked) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertNil(store.record)
    }

    func testForgetClearsPairing() throws {
        let store = MemoryStore()
        store.record = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store)
        pairing.restore()
        try pairing.forget()
        XCTAssertNil(pairing.connection)
        XCTAssertNil(store.record)
    }

    func testSavedRecordRoundTrips() throws {
        let record = try PairingRecord(
            lan: homeLAN(),
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSince1970: 1000))
        )
        XCTAssertEqual(try PairingRecord.decode(record.encoded()), record)
        XCTAssertFalse(record.description.contains(testCredential))
        XCTAssertFalse(String(describing: record.remote!).contains("key"))
    }
}

final class LockedFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false
    var value: Bool {
        get { lock.withLock { flag } }
        set { lock.withLock { flag = newValue } }
    }
}
