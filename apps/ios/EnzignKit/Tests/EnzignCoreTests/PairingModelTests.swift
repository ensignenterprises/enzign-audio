@testable import EnzignCore
import Foundation
import XCTest

@MainActor
final class PairingModelTests: XCTestCase {
    private let homeLink = "enzign-audio://pair?addr=https%3A%2F%2F192.168.1.20%3A8443&pin=\(testPin)&id=p1&code=c1"

    func model(
        store: MemoryStore = MemoryStore(),
        settings: MemoryKeyValues = MemoryKeyValues(),
        networking: FakeNetworking = FakeNetworking(),
        auth: Authentication = Authentication(),
        approvalPoll: TimeInterval = 0.01,
        beforeDisconnect: @escaping () -> Void = {},
        redeem: @escaping @Sendable (PairingCode) async throws -> PairingRecord = { _ in try PairingRecord(lan: homeLAN()) }
    ) -> PairingModel {
        PairingModel(
            credentials: store, settings: settings, redeemer: FakeRedeemer(result: redeem), adminAuthentication: auth,
            approvalPoll: approvalPoll, beforeDisconnect: beforeDisconnect
        ) { record, id, revoked in
            DeviceConnection(record: record, pairingID: id, networking: networking, unauthorized: revoked)
        }
    }

    func testRestoresSavedPairing() throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store)
        pairing.restore()
        XCTAssertNotNil(pairing.connection)
    }

    func testUnreadableStorageAsksToPairAgain() throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        store.failReads = true
        let pairing = model(store: store)
        pairing.restore()
        guard case .unpaired(.storage) = pairing.state else { return XCTFail("\(pairing.state)") }
        try? pairing.forgetUnreadable()
        guard case .unpaired(nil) = pairing.state else { return XCTFail("\(pairing.state)") }
    }

    func testPairsAndSaves() async throws {
        let store = MemoryStore()
        let pairing = model(store: store)
        pairing.restore()
        try await pairing.pair(homeLink, deviceName: "iPhone")
        XCTAssertNotNil(pairing.connection)
        XCTAssertEqual(store.records.count, 1)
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
        let pairing = model(redeem: { _ in throw ServerStatusError(status: 410, detail: "Code expired") })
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
        let pairing = model(store: store, networking: networking, redeem: { _ in
            try PairingRecord(
                remote: RemoteConnection(address: "server", deviceKey: "key"),
                pending: PendingApproval(fingerprint: "AB12", since: Date())
            )
        })
        pairing.restore()
        try await pairing.pair("enzign-audio://pair?addr=invite&code=c1", deviceName: "iPhone")
        guard case let .awaitingApproval(_, fingerprint) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertEqual(fingerprint, "AB12")
        approved.value = true
        for _ in 0..<200 where pairing.connection == nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTAssertNotNil(pairing.connection)
        XCTAssertEqual(store.records.values.first?.approved, true)
    }

    func testRestoredDeviceApprovedLongAgoConnects() async throws {
        let networking = FakeNetworking()
        let store = MemoryStore()
        store.legacy = try PairingRecord(
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
        )
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        for _ in 0..<200 where pairing.connection == nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTAssertNotNil(pairing.connection)
        XCTAssertEqual(store.records.values.first?.approved, true)
    }

    /** Offline first, then a failing server, then the approval that was there all along. */
    func testLateApprovalSurvivesAnUnreachableServer() async throws {
        let networking = FakeNetworking()
        let polls = LockedCounter()
        networking.loopback.respond = { _ in
            switch polls.next() {
            case 1, 2: throw NetworkDown()
            case 3: (503, "{}")
            default: (200, #"{"status":"ok"}"#)
            }
        }
        let store = MemoryStore()
        store.legacy = try PairingRecord(
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
        )
        let pairing = model(store: store, networking: networking, approvalPoll: 0.2)
        pairing.restore()
        // The tunnel pauses before it reconnects, so checks are slower here than in the other tests.
        for _ in 0..<1000 where pairing.connection == nil { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertNotNil(pairing.connection, "\(pairing.state)")
        XCTAssertEqual(store.records.values.first?.approved, true)
    }

    func testDismissedDeviceThatNeverGetsAnAnswerStopsWaiting() async throws {
        let networking = FakeNetworking()
        networking.loopback.respond = { _ in (502, "{}") }
        let store = MemoryStore()
        store.legacy = try PairingRecord(
            remote: RemoteConnection(address: "server", deviceKey: "key"),
            pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
        )
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        for _ in 0..<1000 where !store.records.isEmpty || pairing.activeID != nil { try await Task.sleep(for: .milliseconds(10)) }
        guard case .unpaired(.notApproved) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertTrue(store.records.isEmpty)
    }

    func testExpiryRemovesOnlyThePendingPairing() async throws {
        let networking = FakeNetworking()
        networking.loopback.respond = { _ in (403, "{}") }
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store, networking: networking, redeem: { _ in
            try PairingRecord(
                remote: RemoteConnection(address: "server", deviceKey: "key"),
                pending: PendingApproval(fingerprint: "AB12", since: Date(timeIntervalSinceNow: -3 * 24 * 60 * 60))
            )
        })
        pairing.restore()
        let original = try XCTUnwrap(pairing.activeID)
        try await pairing.pair("enzign-audio://pair?addr=invite&code=c1", deviceName: "Synthetic")
        await waitUntil {
            if case .unpaired(.notApproved) = pairing.state { return true }
            return false
        }
        XCTAssertNil(pairing.activeID)
        XCTAssertEqual(pairing.entries.map(\.id), [original])
        XCTAssertEqual(Set(store.records.keys), [original])
    }

    func testRevocationUnpairs() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { request in
            request.path == "/system/health" ? (401, "{}") : (200, Self.member)
        }
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store, networking: networking)
        pairing.restore()
        let firstID = try XCTUnwrap(pairing.activeID)
        try await pairing.pair(homeLink, deviceName: "Synthetic")
        let revokedID = try XCTUnwrap(pairing.activeID)
        _ = try? await pairing.connection?.client.getHealth()
        for _ in 0..<100 where pairing.connection != nil {
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        guard case .unpaired(.revoked) = pairing.state else { return XCTFail("\(pairing.state)") }
        XCTAssertNil(pairing.activeID)
        XCTAssertEqual(pairing.entries.map(\.id), [firstID])
        XCTAssertNil(store.records[revokedID])
        XCTAssertNotNil(store.records[firstID])
    }

    func testRemoveClosesAndClearsActivePairing() throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store)
        pairing.restore()
        let connection = try XCTUnwrap(pairing.connection)
        try pairing.remove(try XCTUnwrap(pairing.activeID))
        XCTAssertNil(pairing.connection)
        XCTAssertThrowsError(try connection.routes.mediaRequest(path: "/api/v1/media/test", route: .home))
        XCTAssertTrue(store.records.isEmpty)
    }

    nonisolated static let member = """
        {"deviceId":"device","profile":{"id":"member","displayName":"Member","role":"member","createdAt":"2026-01-01T00:00:00Z"}}
        """
    nonisolated static let admin = """
        {"deviceId":"device","profile":{"id":"admin","displayName":"Admin","role":"admin","createdAt":"2026-01-01T00:00:00Z"}}
        """

    func testAddsSwitchesAndRemovesIndependentPairingsOnOneServer() async throws {
        let store = MemoryStore()
        let settings = MemoryKeyValues()
        let networking = FakeNetworking()
        networking.home.respond = { _ in (200, Self.member) }
        let auth = Authentication()
        let pairing = model(store: store, settings: settings, networking: networking, auth: auth, redeem: { code in
            let credential = if case let .home(_, _, secret) = code, secret == "c2" {
                encodeBase64URL(Data(repeating: 1, count: 32))
            } else { testCredential }
            return try PairingRecord(lan: LANConnection(address: homeLAN().address, pin: testPin, credential: credential))
        })
        pairing.restore()
        try await pairing.pair(homeLink, deviceName: "Synthetic")
        let original = try XCTUnwrap(pairing.connection)
        let first = try XCTUnwrap(pairing.activeID)
        await waitUntil { pairing.activeEntry?.role == .member }
        XCTAssertEqual(pairing.activeEntry?.displayName, "Member")
        let saved = BookPosition(bookId: "test-book", partId: "test-part", positionMs: 32, updatedAt: Date())
        PositionLog(store: settings, pairingKey: original.storageKey).save(saved)

        try await pairing.pair(homeLink.replacingOccurrences(of: "c1", with: "c2"), deviceName: "Synthetic")
        let second = try XCTUnwrap(pairing.activeID)
        let newKey = try XCTUnwrap(pairing.connection?.storageKey)
        XCTAssertNotEqual(original.storageKey, newKey)
        XCTAssertNotEqual(store.records[first]?.lan?.credential, store.records[second]?.lan?.credential)
        XCTAssertEqual(Set(pairing.entries.map(\.serverLabel)).count, 1)
        XCTAssertTrue(PositionLog(store: settings, pairingKey: newKey).pending().isEmpty)
        XCTAssertThrowsError(try original.routes.mediaRequest(path: "/api/v1/media/test", route: .home))

        try await pairing.switchTo(first)
        XCTAssertEqual(auth.attempts, 0)
        XCTAssertEqual(pairing.connection?.storageKey, original.storageKey)
        let pending = PositionLog(store: settings, pairingKey: original.storageKey).pending()
        XCTAssertEqual(pending.map(\.positionMs), [32])
        try pairing.remove(second)
        XCTAssertEqual(pairing.activeID, first)
        XCTAssertEqual(Set(store.records.keys), [first])
    }

    func testMigratesLegacyPairingAndDeviceDataOnce() throws {
        let store = MemoryStore()
        let settings = MemoryKeyValues()
        let record = try PairingRecord(lan: homeLAN())
        store.legacy = record
        PositionLog(store: settings, pairingKey: record.legacyStorageKey).save(
            BookPosition(bookId: "test-book", partId: "test-part", positionMs: 32, updatedAt: Date())
        )
        settings.set(Data([1]), forKey: "setup-dismissed-" + record.legacyStorageKey)
        let pairing = model(store: store, settings: settings)
        pairing.restore()

        let id = try XCTUnwrap(pairing.activeID)
        let key = try XCTUnwrap(pairing.connection?.storageKey)
        XCTAssertEqual(store.records[id], record)
        // The legacy item stays until a later launch confirms the saved index.
        XCTAssertNotNil(store.legacy)
        XCTAssertEqual(PositionLog(store: settings, pairingKey: key).pending().map(\.positionMs), [32])
        XCTAssertEqual(settings.data(forKey: "setup-dismissed-" + key), Data([1]))
        let restored = model(store: store, settings: settings)
        restored.restore()
        XCTAssertEqual(restored.activeID, id)
        XCTAssertEqual(restored.entries, pairing.entries)
        XCTAssertNil(store.legacy)
        try restored.remove(id)
        let empty = model(store: store, settings: settings)
        empty.restore()
        XCTAssertTrue(empty.entries.isEmpty)
    }

    func testFailedRedemptionKeepsActiveConnection() async throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let pairing = model(store: store, redeem: { _ in throw NetworkDown() })
        pairing.restore()
        let original = pairing.connection
        do {
            try await pairing.pair(homeLink, deviceName: "Synthetic")
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .unavailable)
        }
        XCTAssertTrue(pairing.connection === original)
        XCTAssertEqual(pairing.entries.count, 1)
    }

    func testLimitRefusesNinthPairing() async throws {
        let pairing = model()
        pairing.restore()
        for _ in 0..<PairingModel.limit {
            try await pairing.pair(homeLink, deviceName: "Synthetic")
        }
        let original = pairing.activeID
        do {
            try await pairing.pair(homeLink, deviceName: "Synthetic")
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .limit)
        }
        XCTAssertEqual(pairing.activeID, original)
        XCTAssertEqual(pairing.entries.count, 8)
    }

    func testAdminRequiresScreenLockAndClosesAfterStoppingPlayback() async throws {
        let auth = Authentication()
        let store = MemoryStore()
        let networking = FakeNetworking()
        networking.home.respond = { _ in (200, Self.admin) }
        store.legacy = try PairingRecord(lan: homeLAN())
        var checks: [Bool] = []
        var outgoing: DeviceConnection?
        let pairing = model(store: store, networking: networking, auth: auth, beforeDisconnect: {
            checks.append((try? outgoing?.routes.mediaRequest(path: "/api/v1/media/test", route: .home)) != nil)
        })
        pairing.restore()
        await waitUntil { pairing.activeEntry?.role == .admin }
        let admin = try XCTUnwrap(pairing.activeID)
        try await pairing.pair(homeLink, deviceName: "Synthetic")
        let original = pairing.activeID
        outgoing = pairing.connection
        auth.failure = .screenLockRequired
        do {
            try await pairing.switchTo(admin)
            XCTFail("expected failure")
        } catch {
            XCTAssertEqual(error, .screenLockRequired)
        }
        XCTAssertEqual(pairing.activeID, original)
        auth.failure = nil
        let before = checks.count
        try await pairing.switchTo(admin)
        XCTAssertEqual(pairing.activeID, admin)
        XCTAssertEqual(auth.attempts, 2)
        XCTAssertEqual(Array(checks.dropFirst(before)), [true])
    }

    func testInactivePendingPairingDoesNotPollAndResumesWhenSelected() async throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let networking = FakeNetworking()
        networking.home.respond = { _ in (200, Self.member) }
        networking.loopback.respond = { _ in (403, "{}") }
        let pairing = model(store: store, networking: networking, redeem: { _ in
            try PairingRecord(
                remote: RemoteConnection(address: "server", deviceKey: "key"),
                pending: PendingApproval(fingerprint: "AB12", since: Date())
            )
        })
        pairing.restore()
        await waitUntil { pairing.activeEntry?.role == .member }
        let member = try XCTUnwrap(pairing.activeID)
        try await pairing.pair("enzign-audio://pair?addr=invite&code=c1", deviceName: "Synthetic")
        let pending = try XCTUnwrap(pairing.activeID)
        await waitUntil { !networking.loopback.sent.isEmpty }
        try await pairing.switchTo(member)
        // A poll already on its way when the profile switched may still arrive.
        try await Task.sleep(for: .milliseconds(60))
        let count = networking.loopback.sent.count
        try await Task.sleep(for: .milliseconds(60))
        XCTAssertEqual(networking.loopback.sent.count, count)
        XCTAssertTrue(networking.fakeTunnels.opened.first?.closed ?? false)
        try await pairing.switchTo(pending)
        await waitUntil { networking.loopback.sent.count > count }
        try await pairing.switchTo(member)
    }

    func testCachedMemberPromotedToAdminStillNeedsScreenLock() async throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let networking = FakeNetworking()
        let promoted = LockedFlag()
        networking.home.respond = { _ in (200, promoted.value ? Self.admin : Self.member) }
        let auth = Authentication()
        let pairing = model(store: store, networking: networking, auth: auth)
        pairing.restore()
        await waitUntil { pairing.activeEntry?.role == .member }
        let cachedMember = try XCTUnwrap(pairing.activeID)
        try await pairing.pair(homeLink, deviceName: "Synthetic")
        promoted.value = true
        auth.failure = .screenLockRequired
        do {
            try await pairing.switchTo(cachedMember)
            XCTFail("expected the screen lock")
        } catch {
            XCTAssertEqual(error, .screenLockRequired)
        }
        XCTAssertNotEqual(pairing.activeID, cachedMember)
        XCTAssertEqual(auth.attempts, 1)
    }

    func testMigrationRepeatsSafelyWhenTheIndexWasNotSaved() throws {
        let store = MemoryStore()
        let record = try PairingRecord(lan: homeLAN())
        store.legacy = record
        let first = model(store: store, settings: MemoryKeyValues())
        first.restore()
        // Defaults lost before they were flushed: the next launch migrates again into the same item.
        let again = model(store: store, settings: MemoryKeyValues())
        again.restore()
        XCTAssertEqual(again.activeID, first.activeID)
        XCTAssertEqual(store.records.count, 1)
        XCTAssertEqual(again.connection?.record, record)
    }

    func testRemovedMigratedPairingStaysRemovedWhenTheIndexWasNotSaved() throws {
        let store = MemoryStore()
        store.legacy = try PairingRecord(lan: homeLAN())
        let first = model(store: store, settings: MemoryKeyValues())
        first.restore()
        try first.remove(try XCTUnwrap(first.activeID))
        // Defaults lost before they were flushed: the removed pairing must not migrate back.
        let again = model(store: store, settings: MemoryKeyValues())
        again.restore()
        XCTAssertTrue(again.entries.isEmpty)
        XCTAssertNil(again.connection)
    }

    private func waitUntil(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<100 where !condition() { try? await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(condition(), file: file, line: line)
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

final class LockedCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    var value: Int { lock.withLock { count } }
    func next() -> Int { lock.withLock { count += 1; return count } }
}

final class LockedFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false
    var value: Bool {
        get { lock.withLock { flag } }
        set { lock.withLock { flag = newValue } }
    }
}
