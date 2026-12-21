@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime

let testPin = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
let testCredential = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA"

func homeLAN(_ address: String = "https://192.168.1.20:8443") -> LANConnection {
    LANConnection(address: address, pin: testPin, credential: testCredential)
}

/** A request a fake transport saw. */
struct SentRequest: Sendable {
    let path: String
    let baseURL: URL
    let authorization: String?
}

/** Answers with a status and JSON body, or fails, and records what it was sent. */
final class FakeTransport: ClientTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var _sent: [SentRequest] = []
    var respond: @Sendable (HTTPRequest) throws -> (Int, String)

    init(respond: @escaping @Sendable (HTTPRequest) throws -> (Int, String) = { _ in (200, #"{"status":"ok"}"#) }) {
        self.respond = respond
    }

    var sent: [SentRequest] { lock.withLock { _sent } }

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL: URL, operationID _: String) async throws -> (HTTPResponse, HTTPBody?) {
        lock.withLock {
            _sent.append(SentRequest(path: request.path ?? "", baseURL: baseURL, authorization: request.headerFields[.authorization]))
        }
        let (status, json) = try respond(request)
        var response = HTTPResponse(status: .init(code: status))
        response.headerFields[.contentType] = "application/json"
        return (response, HTTPBody(json))
    }
}

final class FakeTunnel: Tunnel, @unchecked Sendable {
    let baseURL: URL
    init(port: Int) { baseURL = URL(string: "http://127.0.0.1:\(port)/secret/")! }
    private(set) var closed = false
    func close() { closed = true }
}

final class FakeTunnels: Tunnels, @unchecked Sendable {
    private let lock = NSLock()
    private(set) var opened: [FakeTunnel] = []

    func newDeviceKey() -> String { "device-key" }

    func checkAddress(_ address: String) throws {
        if address.contains("bad") { throw InvalidPairing("tailcat address") }
    }

    func open(address _: String, deviceKey _: String) throws -> Tunnel {
        lock.withLock {
            let tunnel = FakeTunnel(port: 4000 + opened.count)
            opened.append(tunnel)
            return tunnel
        }
    }
}

final class FakeNetworking: Networking, @unchecked Sendable {
    let home = FakeTransport()
    let probe = FakeTransport()
    let loopback = FakeTransport()
    let fakeTunnels = FakeTunnels()
    var tunnels: Tunnels { fakeTunnels }

    func pinnedTransport(_: PinnedServer, timeout: TimeInterval) -> any ClientTransport {
        timeout < 10 ? probe : home
    }

    func loopbackTransport(timeout _: TimeInterval) -> any ClientTransport { loopback }
}

final class MemoryStore: CredentialStore, @unchecked Sendable {
    var legacy: PairingRecord?
    var records: [UUID: PairingRecord] = [:]
    var failReads = false
    var failWrites = false

    func read(id: UUID?) throws -> PairingRecord? {
        if failReads && (id != nil || legacy != nil) { throw InvalidPairing("unreadable") }
        return id.map { records[$0] } ?? legacy
    }

    func write(_ record: PairingRecord, id: UUID?) throws {
        if failWrites { throw InvalidPairing("unwritable") }
        if let id { records[id] = record } else { legacy = record }
    }

    func clear(id: UUID?) throws {
        if let id { records[id] = nil } else { legacy = nil }
    }
}

final class MemoryKeyValues: KeyValueStore, @unchecked Sendable {
    private var values: [String: Data] = [:]
    func data(forKey key: String) -> Data? { values[key] }
    func set(_ data: Data?, forKey key: String) { values[key] = data }
}

struct NetworkDown: Error {}

struct FakeRedeemer: Redeeming {
    var result: @Sendable (PairingCode) async throws -> PairingRecord

    func redeem(_ code: PairingCode, deviceName _: String, now _: Date) async throws -> PairingRecord {
        try await result(code)
    }
}

@MainActor
final class Authentication: AdminAuthenticating {
    var attempts = 0
    var failure: PairingFailure?

    func authenticate() async throws(PairingFailure) {
        attempts += 1
        if let failure { throw failure }
    }
}
