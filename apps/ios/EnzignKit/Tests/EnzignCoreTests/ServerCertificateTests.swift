@testable import EnzignCore
import XCTest

/** A synthetic self-signed P-256 certificate for 192.168.1.20 and fd00::1, valid 2026-12-14 to 2036-12-11. */
private let certificate = Data(base64Encoded: "MIIBmTCCAT6gAwIBAgIUD+zL0EcqGDXcz8ddmvZKF7iuZjgwCgYIKoZIzj0EAwIwFjEUMBIGA1UEAwwLZW56aWduLXRlc3QwHhcNMjYxMjE0MjM0OTA1WhcNMzYxMjExMjM0OTA1WjAWMRQwEgYDVQQDDAtlbnppZ24tdGVzdDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABLu2siR7ic7Qh6XR+UvEOEueoUoi1HYp5F5Ql/EaIkUoV0CW4741rw5ky/NUb5ygXLB0Jkpv9O2CZ8YnUQuTT/6jajBoMB0GA1UdDgQWBBSO5nXcGumAmPtB9p8/d0sB9c5mGjAPBgNVHRMBAf8EBTADAQH/MCEGA1UdEQQaMBiHBMCoARSHEP0AAAAAAAAAAAAAAAAAAAEwEwYDVR0lBAwwCgYIKwYBBQUHAwEwCgYIKoZIzj0EAwIDSQAwRgIhAKRDnDx9kz/KvcD82aSxZGAjPSO1dFaWwwmEIcYLzxwuAiEA10YteZNw9rgK+rHud1rQ8vXl8IEBD9fzhwR6VNULbjo=")!
private let spki = Data(base64Encoded: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEu7ayJHuJztCHpdH5S8Q4S56hSiLUdinkXlCX8RoiRShXQJbjvjWvDmTL81RvnKBcsHQmSm/07YJnxidRC5NP/g==")!
private let pin = "6UAkLDE_RnLSjYwm_Lg-_EF8xy_QUD5O59wBr_M62rc"
private let inValidity = Date(timeIntervalSince1970: 1_900_000_000) // 2030

final class ServerCertificateTests: XCTestCase {
    /** Hashes only the expected key to the pin, so the test checks which bytes are hashed. */
    private func sha256(_ data: Data) -> [UInt8] {
        data == spki ? (try! decodeConnectionSecret(pin)) : [UInt8](repeating: 0, count: 32)
    }

    func testReadsKeyValidityAndAddresses() throws {
        let parsed = try ServerCertificate(der: certificate)
        XCTAssertEqual(parsed.subjectPublicKeyInfo, spki)
        XCTAssertEqual(parsed.ipAddresses, [[192, 168, 1, 20], [0xFD, 0] + Array(repeating: 0, count: 13) + [1]])
        XCTAssertLessThan(parsed.notBefore, inValidity)
        XCTAssertGreaterThan(parsed.notAfter, inValidity)
    }

    func testAcceptsMatchingServer() throws {
        let parsed = try ServerCertificate(der: certificate)
        XCTAssertNoThrow(try parsed.check(against: PinnedServer(address: "https://192.168.1.20:8443", pin: pin), now: inValidity, sha256: sha256))
        XCTAssertNoThrow(try parsed.check(against: PinnedServer(address: "https://[fd00::1]:8443", pin: pin), now: inValidity, sha256: sha256))
    }

    func testRejectsWrongPinAddressOrTime() throws {
        let parsed = try ServerCertificate(der: certificate)
        let other = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA"
        XCTAssertThrowsError(try parsed.check(against: PinnedServer(address: "https://192.168.1.20", pin: other), now: inValidity, sha256: sha256))
        XCTAssertThrowsError(try parsed.check(against: PinnedServer(address: "https://192.168.1.21", pin: pin), now: inValidity, sha256: sha256))
        XCTAssertThrowsError(try parsed.check(against: PinnedServer(address: "https://192.168.1.20", pin: pin), now: Date(timeIntervalSince1970: 0), sha256: sha256))
    }

    func testRejectsTruncatedCertificates() {
        for length in [0, 1, 10, certificate.count / 2, certificate.count - 1] {
            XCTAssertThrowsError(try ServerCertificate(der: certificate.prefix(length)), "\(length)")
        }
    }

    func testParsesIPv6Literals() {
        XCTAssertEqual(ipAddressBytes("::1"), Array(repeating: 0, count: 15) + [1])
        XCTAssertEqual(ipAddressBytes("fe80::1:2"), [0xFE, 0x80] + Array(repeating: 0, count: 10) + [0, 1, 0, 2])
        XCTAssertNil(ipAddressBytes("1::2::3"))
        XCTAssertNil(ipAddressBytes("fe80::1%en0"))
        XCTAssertNil(ipAddressBytes("host"))
    }
}
