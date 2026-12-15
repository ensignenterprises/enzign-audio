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
        XCTAssertEqual(CoverArt.stableHash("abc"), 96354)
    }

    func testKeychainRoundTrip() throws {
        let store = KeychainCredentialStore()
        try store.clear()
        XCTAssertNil(try store.read())
        let record = try PairingRecord(lan: LANConnection(
            address: "https://192.168.1.20:8443",
            pin: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            credential: "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA"
        ))
        try store.write(record)
        XCTAssertEqual(try store.read(), record)
        try store.write(record.approving())
        try store.clear()
        XCTAssertNil(try store.read())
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
            SpotifyPkce.challenge("dBjftJeZ4CVP-mJ92K9I7-zv1mIgK_4lq0vvbM6QiYw"),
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
