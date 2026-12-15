@testable import EnzignCore
import XCTest

final class PairingCodeTests: XCTestCase {
    private let pin = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    func testParsesHomeCode() throws {
        let link = "enzign-audio://pair?addr=https%3A%2F%2F192.168.1.20%3A8443&pin=\(pin)&id=p1&code=c%2B1"
        guard case let .home(server, id, code) = try PairingCode.parse(link) else { return XCTFail("not home") }
        XCTAssertEqual(server.host, "192.168.1.20")
        XCTAssertEqual(server.port, 8443)
        XCTAssertEqual(id, "p1")
        XCTAssertEqual(code, "c+1")
    }

    func testParsesTailcatInvite() throws {
        XCTAssertEqual(try PairingCode.parse(" enzign-audio://pair?addr=abc123&code=x&extra=1 "), .remote(address: "abc123", code: "x"))
    }

    func testRejectsMalformedLinks() {
        for link in [
            "https://pair?addr=abc&code=x",
            "enzign-audio://other?addr=abc&code=x",
            "enzign-audio://pair?addr=abc",
            "enzign-audio://pair?addr=abc&code=x&code=y",
            "enzign-audio://pair?addr=abc&code=",
            "enzign-audio://pair?addr=abc:1&code=x",
            "enzign-audio://pair?addr=https%3A%2F%2Fhost.example&pin=\(pin)&id=p&code=c",
            "enzign-audio://pair?addr=https%3A%2F%2F10.0.0.1&pin=short&id=p&code=c",
            "enzign-audio://pair/path?addr=abc&code=x",
            "enzign-audio://pair?addr=abc&code=x#f",
        ] {
            XCTAssertThrowsError(try PairingCode.parse(link), link)
        }
    }

    func testRejectsNonCanonicalSecrets() {
        XCTAssertNoThrow(try decodeConnectionSecret(pin))
        XCTAssertThrowsError(try decodeConnectionSecret("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB"))
        XCTAssertThrowsError(try decodeConnectionSecret(pin + "="))
    }

    func testIPv6HomeServer() throws {
        let server = try PinnedServer(address: "https://[fd00::1]:8443", pin: pin)
        XCTAssertEqual(server.host, "fd00::1")
        XCTAssertEqual(server.origin.absoluteString, "https://[fd00::1]:8443")
        XCTAssertTrue(server.sameOrigin(URL(string: "https://[fd00::1]:8443/api/v1/me")!))
        XCTAssertFalse(server.sameOrigin(URL(string: "https://[fd00::2]:8443/api/v1/me")!))
    }
}
