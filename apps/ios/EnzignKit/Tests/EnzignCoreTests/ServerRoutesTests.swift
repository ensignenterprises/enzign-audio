@testable import EnzignCore
import Foundation
import XCTest

final class ServerRoutesTests: XCTestCase {
    func testEmbeddedReadRecoversFromAColdLoopbackConnection() async throws {
        for code in [URLError.Code.secureConnectionFailed, .timedOut, .networkConnectionLost] {
            let networking = FakeNetworking()
            let record = try PairingRecord(lan: homeLAN("https://127.0.0.1:8443"), onDevice: true)
            let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
            networking.home.respond = { [weak home = networking.home] _ in
                if home?.sent.count == 1 { throw URLError(code) }
                return (200, #"{"status":"ok"}"#)
            }
            _ = try await connection.client.getHealth().ok
            XCTAssertEqual(networking.home.sent.map(\.authorization), Array(repeating: "Bearer \(testCredential)", count: 2))
            XCTAssertTrue(networking.loopback.sent.isEmpty)
            XCTAssertNotNil(connection.routes.status.home.lastWorked)
        }
    }

    func testEmbeddedRetriesAreBoundedAndNeverReplayWritesOrTrustRejections() async throws {
        let networking = FakeNetworking()
        let record = try PairingRecord(lan: homeLAN("https://127.0.0.1:8443"), onDevice: true)
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        networking.home.respond = { _ in throw URLError(.timedOut) }
        _ = try? await connection.client.getHealth()
        XCTAssertEqual(networking.home.sent.count, 2)
        _ = try? await connection.client.addFavorite(path: .init(kind: .album, itemId: "a1"))
        XCTAssertEqual(networking.home.sent.count, 3)
        for code in [URLError.Code.serverCertificateUntrusted, .cancelled] {
            networking.home.respond = { _ in throw URLError(code) }
            _ = try? await connection.client.getHealth()
        }
        XCTAssertEqual(networking.home.sent.count, 5)
        networking.home.respond = { _ in throw URLError(.secureConnectionFailed) }
        let lan = DeviceConnection(record: try PairingRecord(lan: homeLAN()), pairingID: UUID(), networking: networking) {}
        _ = try? await lan.client.getHealth()
        XCTAssertEqual(networking.home.sent.count, 6)
        XCTAssertTrue(networking.loopback.sent.isEmpty)
    }

    func testHomeOnlySendsCredentialToPinnedServer() async throws {
        let networking = FakeNetworking()
        let connection = DeviceConnection(record: try PairingRecord(lan: homeLAN()), pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        let sent = try XCTUnwrap(networking.home.sent.first)
        XCTAssertEqual(sent.baseURL.absoluteString, "https://192.168.1.20:8443/api/v1")
        XCTAssertEqual(sent.path, "/system/health")
        XCTAssertEqual(sent.authorization, "Bearer \(testCredential)")
        XCTAssertTrue(networking.loopback.sent.isEmpty)
    }

    func testAwayUsesTunnelWithoutCredential() async throws {
        let networking = FakeNetworking()
        let record = try PairingRecord(remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        let sent = try XCTUnwrap(networking.loopback.sent.first)
        XCTAssertEqual(sent.baseURL.absoluteString, "http://127.0.0.1:4000/secret/api/v1")
        XCTAssertNil(sent.authorization)
        connection.close()
        XCTAssertTrue(networking.fakeTunnels.opened.allSatisfy(\.closed))
    }

    func testFallsBackAwayWhenHomeIsUnreachable() async throws {
        let networking = FakeNetworking()
        networking.probe.respond = { _ in throw NetworkDown() }
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        XCTAssertTrue(networking.home.sent.isEmpty)
        XCTAssertEqual(networking.loopback.sent.count, 1)
        XCTAssertEqual(connection.routes.selector.chosen, .away)
    }

    func testStatusShowsWhyHomeFailedAndThatAwayWorks() async throws {
        let networking = FakeNetworking()
        networking.probe.respond = { _ in throw URLError(.timedOut) }
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        let status = connection.routes.status
        XCTAssertTrue(status.hasHome && status.hasAway)
        XCTAssertEqual(status.route, .away)
        XCTAssertEqual(status.home.failure, "home did not answer: timed out")
        XCTAssertNil(status.home.lastWorked)
        XCTAssertNotNil(status.away.lastWorked)
        XCTAssertNil(status.away.failure)
    }

    func testStatusShowsTunnelFailures() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { _ in throw URLError(.cannotConnectToHost) }
        networking.loopback.respond = { _ in (502, "{}") }
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        _ = try? await connection.client.getHealth()
        let status = connection.routes.status
        XCTAssertEqual(status.home.failure, "could not connect")
        XCTAssertEqual(status.away.failure, "the tunnel could not reach the server")
        XCTAssertNotNil(status.away.lastFailed)
    }

    func testStatusOfAHomeOnlyPairingHasNoAwayRoute() async throws {
        let networking = FakeNetworking()
        let connection = DeviceConnection(record: try PairingRecord(lan: homeLAN()), pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        let status = connection.routes.status
        XCTAssertFalse(status.hasAway)
        XCTAssertNotNil(status.home.lastWorked)
    }

    func testRetriesIdempotentRequestAwayAfterHomeFails() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { _ in throw NetworkDown() }
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        _ = try await connection.client.getHealth().ok
        XCTAssertEqual(networking.home.sent.count, 1)
        XCTAssertEqual(networking.loopback.sent.count, 1)
    }

    func testDoesNotRetryWritesAway() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { _ in throw NetworkDown() }
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        do {
            _ = try await connection.client.addFavorite(path: .init(kind: .album, itemId: "a1"))
            XCTFail("expected the write to fail")
        } catch {
            XCTAssertTrue(error.isConnectionFailure)
        }
        XCTAssertTrue(networking.loopback.sent.isEmpty)
    }

    func testUnauthorizedReportsRevocation() async throws {
        let networking = FakeNetworking()
        networking.home.respond = { _ in (401, #"{"title":"Unauthorized","status":401,"detail":"revoked"}"#) }
        let revoked = expectation(description: "revoked")
        let connection = DeviceConnection(record: try PairingRecord(lan: homeLAN()), pairingID: UUID(), networking: networking) {
            revoked.fulfill()
        }
        do {
            _ = try await connection.client.getHealth()
            XCTFail("expected a refusal")
        } catch {
            XCTAssertEqual(error.serverStatus, 401)
            XCTAssertEqual(error.serverStatusError?.detail, "revoked")
        }
        await fulfillment(of: [revoked], timeout: 1)
    }

    func testMediaRequestsFollowRoute() throws {
        let networking = FakeNetworking()
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let routes = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}.routes
        let home = try routes.mediaRequest(path: "/api/v1/media/tracks/t1?formats=mp3:mp3", route: .home)
        XCTAssertEqual(home.url?.absoluteString, "https://192.168.1.20:8443/api/v1/media/tracks/t1?formats=mp3:mp3")
        XCTAssertEqual(home.value(forHTTPHeaderField: "Authorization"), "Bearer \(testCredential)")
        let away = try routes.mediaRequest(path: "/api/v1/media/tracks/t1", route: .away)
        XCTAssertEqual(away.url?.absoluteString, "http://127.0.0.1:4000/secret/api/v1/media/tracks/t1")
        XCTAssertNil(away.value(forHTTPHeaderField: "Authorization"))
        XCTAssertThrowsError(try routes.mediaRequest(path: "//evil.example/x", route: .home))
        XCTAssertThrowsError(try routes.mediaRequest(path: "https://evil.example/x", route: .home))
    }

    func testAwayFailureReopensForNextRequest() async throws {
        for status in [502, nil] as [Int?] {
            let networking = FakeNetworking()
            let record = try PairingRecord(remote: RemoteConnection(address: "server", deviceKey: "key"))
            let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
            let healthy = networking.loopback.respond
            networking.loopback.respond = { _ in
                if let status { return (status, "{}") }
                throw NetworkDown()
            }
            _ = try? await connection.client.getHealth()
            XCTAssertEqual(networking.fakeTunnels.opened.map(\.closed), [true])
            networking.loopback.respond = healthy
            _ = try await connection.client.getHealth().ok
            _ = try await connection.client.getHealth().ok
            XCTAssertEqual(networking.fakeTunnels.opened.map(\.closed), [true, false])
            connection.close()
        }
    }

    func testMediaReusesHealthyBridgeAndReopensAfterNetworkChangeAndFailure() throws {
        for status in [502, nil] as [Int?] {
            let networking = FakeNetworking()
            let record = try PairingRecord(remote: RemoteConnection(address: "server", deviceKey: "key"))
            let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
            let routes = connection.routes
            let path = "/api/v1/media/tracks/t1"
            let first = try routes.mediaRequest(path: path, route: .away)
            XCTAssertEqual(first.url, try routes.mediaRequest(path: path, route: .away).url)

            connection.networkChanged()
            let second = try routes.mediaRequest(path: path, route: .away)
            XCTAssertNotEqual(first.url, second.url)
            routes.mediaFinished(route: .away, url: first.url, status: status)
            XCTAssertEqual(second.url, try routes.mediaRequest(path: path, route: .away).url)

            routes.mediaFinished(route: .away, url: second.url, status: status)
            let third = try routes.mediaRequest(path: path, route: .away)
            XCTAssertNotEqual(second.url, third.url)
            XCTAssertEqual(networking.fakeTunnels.opened.map(\.closed), [true, true, false])
            connection.close()
        }
    }

    func testRepeatedAwayFailuresBackOffUntilNetworkChanges() throws {
        let networking = FakeNetworking()
        let record = try PairingRecord(remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking) {}
        let routes = connection.routes
        let path = "/api/v1/media/tracks/t1"
        for _ in 0..<2 {
            let request = try routes.mediaRequest(path: path, route: .away)
            routes.mediaFinished(route: .away, url: request.url, status: 502)
        }
        XCTAssertThrowsError(try routes.mediaRequest(path: path, route: .away))
        XCTAssertEqual(networking.fakeTunnels.opened.count, 2)
        connection.networkChanged()
        _ = try routes.mediaRequest(path: path, route: .away)
        XCTAssertEqual(networking.fakeTunnels.opened.count, 3)
        connection.close()
    }

    func testNetworkChangeTriesHomeAgain() async throws {
        let probe = ProbeResults([false, true])
        let selector = RouteSelector(hasHome: true, hasAway: true) { await probe.next() }
        let first = await selector.select()
        XCTAssertEqual(first, .away)
        selector.networkChanged()
        let second = await selector.select()
        XCTAssertEqual(second, .home)
    }

    func testFailedHomeSwitchesAway() async {
        let selector = RouteSelector(hasHome: true, hasAway: true) { true }
        let first = await selector.select()
        XCTAssertEqual(first, .home)
        selector.failed(.home)
        XCTAssertEqual(selector.chosen, .away)
    }

    func testParsesServerDates() throws {
        let dates = ServerDates()
        XCTAssertEqual(try dates.decode("2026-01-02T03:04:05Z").timeIntervalSince1970, 1_767_323_045)
        XCTAssertEqual(try dates.decode("2026-01-02T03:04:05.123456789Z").timeIntervalSince1970, 1_767_323_045.123, accuracy: 0.001)
        XCTAssertEqual(try dates.decode("2026-01-02T05:04:05.5+02:00").timeIntervalSince1970, 1_767_323_045.5, accuracy: 0.001)
        XCTAssertThrowsError(try dates.decode("yesterday"))
    }

    func testAsksForSmallerCopiesOnlyAwayFromHome() async throws {
        final class Choice: @unchecked Sendable { var original = false }
        let choice = Choice()
        let quality = AwayQuality { choice.original }
        let networking = FakeNetworking()
        let record = try PairingRecord(lan: homeLAN(), remote: RemoteConnection(address: "server", deviceKey: "key"))
        let connection = DeviceConnection(record: record, pairingID: UUID(), networking: networking, quality: quality) {}
        let track = "/api/v1/media/tracks/one?formats=mp4:aac"
        XCTAssertEqual(try connection.routes.mediaRequest(path: track, route: .home).url?.query, "formats=mp4:aac")
        XCTAssertEqual(try connection.routes.mediaRequest(path: track, route: .away).url?.query, "formats=mp4:aac&quality=high")
        XCTAssertEqual(try connection.routes.mediaRequest(path: track, route: .away, original: true).url?.query, "formats=mp4:aac")
        _ = try await connection.client.getHealth().ok
        XCTAssertFalse(connection.routes.savesData)

        networking.probe.respond = { _ in throw NetworkDown() }
        connection.networkChanged()
        networking.loopback.respond = { _ in (202, "") }
        _ = try? await connection.client.prewarmTrack(path: .init(trackId: "two"))
        XCTAssertEqual(networking.loopback.sent.last?.path, "/library/prewarm/two?quality=high")
        XCTAssertTrue(connection.routes.savesData)
        let tunnelOnly = try PairingRecord(remote: RemoteConnection(address: "server", deviceKey: "key"))
        XCTAssertTrue(DeviceConnection(record: tunnelOnly, pairingID: UUID(), networking: networking, quality: quality) {}.routes.savesData)
        choice.original = true
        XCTAssertFalse(connection.routes.savesData)
        XCTAssertEqual(try connection.routes.mediaRequest(path: track, route: .away).url?.query, "formats=mp4:aac")
    }
}

actor ProbeResults {
    private var results: [Bool]
    init(_ results: [Bool]) { self.results = results }
    func next() -> Bool { results.isEmpty ? false : results.removeFirst() }
}
