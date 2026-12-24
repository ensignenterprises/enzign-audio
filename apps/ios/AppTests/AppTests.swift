@testable import EnzignArchive
import EnzignCore
import XCTest

final class AppTests: XCTestCase {
    func testMediaTypesMapToUniformTypes() {
        XCTAssertEqual(MediaLoader.uniformType("audio/mpeg"), "public.mp3")
        XCTAssertEqual(MediaLoader.uniformType("audio/mp4"), "public.mpeg-4-audio")
        XCTAssertEqual(MediaLoader.uniformType("audio/flac"), "org.xiph.flac")
        XCTAssertEqual(MediaLoader.uniformType(nil), "public.audio")
    }

    func testMediaURLsKeepPathAndQuery() throws {
        let url = try XCTUnwrap(MediaLoader.url(for: "/api/v1/media/tracks/t%201?formats=mp3:mp3"))
        XCTAssertEqual(url.scheme, MediaLoader.scheme)
        XCTAssertEqual(url.host, "media")
        let parts = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        XCTAssertEqual(parts.percentEncodedPath, "/api/v1/media/tracks/t%201")
        XCTAssertEqual(parts.percentEncodedQuery, "formats=mp3:mp3")
    }

    func testCoverHashIsStable() {
        // Java's "abc".hashCode(), so a title draws the same cover on every launch.
        XCTAssertEqual(DrawnCover.stableHash("abc"), 96354)
    }

    func testAppCarriesItsLicensesAndPrivacyManifest() throws {
        for document in LicenseDocument.allCases {
            let text = try XCTUnwrap(document.text(), document.title)
            XCTAssertGreaterThan(LicenseDocument.paragraphs(text).count, 1, document.title)
        }
        XCTAssertNotNil(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
    }

    func testKeychainRoundTrip() throws {
        let store = KeychainCredentialStore()
        let id = UUID()
        let otherID = UUID()
        defer {
            try? store.clear(id: id)
            try? store.clear(id: otherID)
        }
        XCTAssertNil(try store.read(id: id))
        let record = try PairingRecord(lan: LANConnection(
            address: "https://192.168.1.20:8443",
            pin: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            credential: "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA"
        ))
        let other = try PairingRecord(remote: RemoteConnection(address: "synthetic-server", deviceKey: "synthetic-key"))
        try store.write(record, id: id)
        try store.write(other, id: otherID)
        XCTAssertEqual(try store.read(id: id), record)
        XCTAssertEqual(try store.read(id: otherID), other)
        try store.clear(id: id)
        XCTAssertNil(try store.read(id: id))
        XCTAssertEqual(try store.read(id: otherID), other)
    }
}

final class TunnelTests: XCTestCase {
    func testAcceptsBridgeBaseWithSecretPrefix() {
        let url = TailcatTunnels.bridgeURL("http://127.0.0.1:53412/b3Jq8xK2mVt9pL0aQwErTyUiOp1234567890abcdEFG/")
        XCTAssertNotNil(url)
    }

    func testRejectsOtherBridgeAddresses() {
        XCTAssertNil(TailcatTunnels.bridgeURL("http://127.0.0.1:53412/secret"))
        XCTAssertNil(TailcatTunnels.bridgeURL("https://127.0.0.1:53412/secret/"))
        XCTAssertNil(TailcatTunnels.bridgeURL("http://example.com:53412/secret/"))
    }
}

final class StreamingTests: XCTestCase {
    func testPkceChallengeMatchesRfc7636AppendixB() {
        XCTAssertEqual(
            SpotifyPkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        )
    }

    func testSpotifyKeychainRoundTrip() throws {
        let store = KeychainSpotifyStore()
        try store.clear()
        XCTAssertNil(try store.read())
        let tokens = SpotifyTokens(accessToken: "a", refreshToken: "r", expiresAt: Date(timeIntervalSince1970: 1_800_000_000))
        try store.write(tokens)
        XCTAssertEqual(try store.read(), tokens)
        try store.clear()
        XCTAssertNil(try store.read())
    }

    @MainActor
    func testUnconfiguredBuildHidesStreaming() {
        // CI builds without keys, so both services stay hidden.
        XCTAssertNil(SpotifyModel.fromBundle())
        XCTAssertNil(AppleMusicModel.fromBundle())
    }
}
