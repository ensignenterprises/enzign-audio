@testable import EnzignCore
import Foundation
import XCTest

@MainActor
final class HouseholdTests: XCTestCase {
    func testInviteValidityMapsToGeneratedRequest() {
        var options = InviteOptions()
        XCTAssertEqual(options.request(for: "Synthetic").profileName, "Synthetic")
        XCTAssertEqual(options.request(for: "Synthetic").homeOnly, false)
        XCTAssertEqual(options.request(for: "Synthetic").validMinutes, 5)

        for (validity, minutes) in [(InviteValidity.fiveMinutes, 5), (.oneHour, 60), (.oneDay, 1440)] {
            options.validity = validity
            XCTAssertEqual(options.request(for: "Synthetic").validMinutes, minutes)
        }
        options.homeOnly = true
        XCTAssertEqual(options.request(for: "Synthetic").homeOnly, true)
        XCTAssertEqual(options.request(for: "Synthetic").validMinutes, 5)
    }

    func testCountdownRoundsUpAndStopsAtExpiry() {
        let now = Date(timeIntervalSince1970: 1000)
        XCTAssertEqual(InviteOptions.secondsRemaining(until: now.addingTimeInterval(300), now: now), 300)
        XCTAssertEqual(InviteOptions.secondsRemaining(until: now.addingTimeInterval(0.01), now: now), 1)
        XCTAssertEqual(InviteOptions.secondsRemaining(until: now, now: now), 0)
        XCTAssertEqual(InviteOptions.secondsRemaining(until: now.addingTimeInterval(-1), now: now), 0)
    }

    func testUpdatesCountsAndFindsOnlyNewDevicesForTheInvitedProfile() async throws {
        let transport = FakeTransport { request in
            switch (request.method, request.path) {
            case (.get, "/devices"):
                return (200, """
                    {"items":[
                      {"id":"existing","name":"Existing","profileId":"member","pairedAt":"2026-01-01T00:00:00Z"},
                      {"id":"arrived","name":"Arrived","profileId":"member","pairedAt":"2026-01-01T00:00:00Z",
                       "status":"pending","fingerprint":"XXXX-XXXX-XXXX-XXXX"},
                      {"id":"other","name":"Other","profileId":"other-profile","pairedAt":"2026-01-01T00:00:00Z",
                       "status":"pending"}
                    ]}
                    """)
            case (.post, "/devices/arrived/approval"), (.delete, "/devices/existing"): return (204, "")
            default: throw NetworkDown()
            }
        }
        let household = HouseholdModel(client: makeClient(transport))
        try await household.refreshDevices()
        XCTAssertEqual(household.pendingCount, 2)
        XCTAssertEqual(household.devices(for: "member").count, 2)
        let arrivals = household.arrivals(for: "member", after: ["existing"])
        XCTAssertEqual(arrivals.map(\.id), ["arrived"])
        XCTAssertEqual(arrivals.first?.fingerprint, "XXXX-XXXX-XXXX-XXXX")

        try await household.approveDevice("arrived")
        XCTAssertEqual(household.pendingCount, 1)
        try await household.revokeDevice("existing")
        XCTAssertEqual(household.devices(for: "member").map(\.id), ["arrived"])
    }

    func testProfileDeletionRefusalsUseProblemType() async {
        let transport = FakeTransport { request in
            let type = request.path == "/profiles/owner" ? "own-profile" : "last-admin"
            return (409, """
                {"type":"https://example.invalid/problems/\(type)","title":"Conflict","status":409}
                """)
        }
        let household = HouseholdModel(client: makeClient(transport))
        for (id, message) in [
            ("owner", "Use another admin device to delete this profile."),
            ("last", "Keep at least one admin profile."),
        ] {
            do {
                try await household.deleteProfile(id)
                XCTFail("expected refusal")
            } catch {
                XCTAssertEqual(HouseholdModel.message(for: error, fallback: "Failed"), message)
            }
        }
    }
}
