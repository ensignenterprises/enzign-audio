import EnzignAPI
@testable import EnzignCore
import XCTest

final class ServerFitTests: XCTestCase {
    private func server(_ revision: Int?, versions: [String] = ["v1"]) -> Components.Schemas.SystemInfo {
        .init(name: "Enzign Archive", version: "1.0.0", apiVersions: versions, apiRevision: revision, capabilities: [])
    }

    func testAcceptsServersFromBeforeTheyReportedARevision() {
        XCTAssertEqual(ServerFit(server(nil)), .ok)
        XCTAssertEqual(ServerFit(server(7)), .ok)
    }

    func testNoticesAServerThatLacksWhatTheAppNeeds() {
        XCTAssertEqual(ServerFit(server(nil), needed: 1), .serverTooOld)
        XCTAssertEqual(ServerFit(server(1), needed: 2), .serverTooOld)
        XCTAssertEqual(ServerFit(server(2), needed: 2), .ok)
    }

    func testNoticesAServerThatDroppedThisAppsVersion() {
        XCTAssertEqual(ServerFit(server(9, versions: ["v2"])), .appTooOld)
    }

    func testTellsOnlyTheOwnerToUpdateTheServer() throws {
        XCTAssertNil(ServerFit.ok.message(owner: true))
        XCTAssertTrue(try XCTUnwrap(ServerFit.serverTooOld.message(owner: true)).contains("Update the server"))
        XCTAssertTrue(try XCTUnwrap(ServerFit.serverTooOld.message(owner: false)).contains("Ask its owner"))
    }
}
