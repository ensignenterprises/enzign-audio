@testable import EnzignCore
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest

/** Answers requests from a script and records them. No network is touched. */
final class ScriptedHTTP: SpotifyHTTP, @unchecked Sendable {
    private let lock = NSLock()
    private var answers: [(Data, Int)]
    private(set) var requests: [URLRequest] = []

    init(_ answers: [(String, Int)]) {
        self.answers = answers.map { (Data($0.0.utf8), $0.1) }
    }

    func send(_ request: URLRequest) async throws -> (Data, Int) {
        try lock.withLock {
            requests.append(request)
            guard !answers.isEmpty else { throw URLError(.notConnectedToInternet) }
            return answers.removeFirst()
        }
    }

    var forms: [String] { requests.map { String(decoding: $0.httpBody ?? Data(), as: UTF8.self) } }
}

final class MemoryTokenStore: SpotifyTokenStore, @unchecked Sendable {
    private let lock = NSLock()
    private var saved: SpotifyTokens?
    var failReads = false

    func read() throws -> SpotifyTokens? {
        try lock.withLock {
            if failReads { throw CocoaError(.fileReadCorruptFile) }
            return saved
        }
    }

    func write(_ tokens: SpotifyTokens) throws { lock.withLock { saved = tokens } }
    func clear() throws { lock.withLock { saved = nil } }
    var current: SpotifyTokens? { lock.withLock { saved } }
}

private let fixedStart = Date(timeIntervalSince1970: 1_800_000_000)

final class SpotifyTests: XCTestCase {
    private let id = "0123456789abcdef0123456789abcdef"
    private var config: SpotifyConfig { SpotifyConfig.parse(id)! }
    private let start = fixedStart

    private func tokenJSON(_ access: String, refresh: String? = nil, expiresIn: Int = 3600) -> String {
        let refreshPart = refresh.map { #","refresh_token":"\#($0)""# } ?? ""
        return #"{"access_token":"\#(access)","token_type":"Bearer","expires_in":\#(expiresIn)\#(refreshPart)}"#
    }

    func testClientIdMustBe32LowercaseHex() {
        XCTAssertEqual(SpotifyConfig.parse(" \(id) ")?.clientId, id)
        for bad in [nil, "", "$(SPOTIFY_CLIENT_ID)", id.uppercased(), String(id.dropLast()), id + "0", "g" + id.dropFirst()] {
            XCTAssertNil(SpotifyConfig.parse(bad), String(describing: bad))
        }
    }

    func testAuthorizeURLCarriesPkceAndNoSecret() throws {
        let url = config.authorizeURL(state: "s+1", challenge: "c_h-a")
        let items = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        let query = Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        XCTAssertEqual(url.host, "accounts.spotify.com")
        XCTAssertEqual(query["client_id"], id)
        XCTAssertEqual(query["response_type"], "code")
        XCTAssertEqual(query["redirect_uri"], "com.ensignenterprises.audio://spotify/callback")
        XCTAssertEqual(query["code_challenge_method"], "S256")
        XCTAssertEqual(query["code_challenge"], "c_h-a")
        XCTAssertEqual(query["state"], "s+1")
        XCTAssertEqual(query["scope"], "playlist-read-private playlist-read-collaborative user-library-read app-remote-control")
        XCTAssertNil(query["client_secret"])
        XCTAssertTrue(url.absoluteString.contains("state=s%2B1"))
    }

    func testCallbackAcceptsOnlyTheExactRedirectWithItsState() {
        let good = "com.ensignenterprises.audio://spotify/callback"
        XCTAssertEqual(SpotifyCallback.parse(URL(string: "\(good)?code=abc&state=st"), expectedState: "st"), .code("abc"))
        XCTAssertEqual(SpotifyCallback.parse(URL(string: "\(good)?error=access_denied&state=st"), expectedState: "st"), .denied)
        for bad in [
            "\(good)?code=abc&state=other",
            "\(good)?code=abc",
            "\(good)?code=abc&state=st&state=st",
            "\(good)?code=abc&code=def&state=st",
            "\(good)?code=&state=st",
            "\(good)?code=abc&error=x&state=st",
            "\(good)?code=abc&state=st#frag",
            "com.ensignenterprises.audio://spotify/other?code=abc&state=st",
            "com.ensignenterprises.audio://evil/callback?code=abc&state=st",
            "https://spotify/callback?code=abc&state=st",
            "enzign-audio://spotify/callback?code=abc&state=st",
        ] {
            XCTAssertEqual(SpotifyCallback.parse(URL(string: bad), expectedState: "st"), .invalid, bad)
        }
        XCTAssertEqual(SpotifyCallback.parse(URL(string: "\(good)?code=abc&state="), expectedState: ""), .invalid)
        XCTAssertEqual(SpotifyCallback.parse(nil, expectedState: "st"), .invalid)
    }

    func testAttemptsAreRandomAndWithinPkceLimits() {
        let one = SpotifyAttempt.random()
        let two = SpotifyAttempt.random()
        XCTAssertNotEqual(one.verifier, two.verifier)
        XCTAssertNotEqual(one.state, two.state)
        XCTAssertTrue((43...128).contains(one.verifier.count))
        XCTAssertTrue(one.verifier.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || "-._~".contains($0)) })
        XCTAssertEqual(SpotifyAttempt.base64url(Data([0xfb, 0xff, 0xfe])), "-__-")
    }

    func testTokensNeverPrint() {
        let tokens = SpotifyTokens(accessToken: "ACCESS", refreshToken: "REFRESH", expiresAt: start)
        var dumped = ""
        dump(tokens, to: &dumped)
        for text in ["\(tokens)", String(reflecting: tokens), dumped] {
            XCTAssertFalse(text.contains("ACCESS"), text)
            XCTAssertFalse(text.contains("REFRESH"), text)
        }
    }

    func testRedeemSendsVerifierAndSavesTokens() async throws {
        let http = ScriptedHTTP([(tokenJSON("a1", refresh: "r1"), 200)])
        let store = MemoryTokenStore()
        let auth = SpotifyAuth(config: config, http: http, store: store, now: { fixedStart })
        try await auth.redeem(code: "the code", verifier: "ver")
        XCTAssertEqual(store.current?.accessToken, "a1")
        XCTAssertEqual(store.current?.refreshToken, "r1")
        let form = try XCTUnwrap(http.forms.first)
        XCTAssertTrue(form.contains("grant_type=authorization_code"))
        XCTAssertTrue(form.contains("code=the%20code"))
        XCTAssertTrue(form.contains("code_verifier=ver"))
        XCTAssertTrue(form.contains("redirect_uri=com.ensignenterprises.audio%3A%2F%2Fspotify%2Fcallback"))
        XCTAssertFalse(form.contains("secret"))
        XCTAssertEqual(http.requests.first?.url, SpotifyConfig.tokenURL)
        let token = try await auth.accessToken()
        XCTAssertEqual(token, "a1")
    }

    func testRedeemRejectsResponsesWithoutRefreshToken() async {
        let auth = SpotifyAuth(config: config, http: ScriptedHTTP([(tokenJSON("a1"), 200)]), store: MemoryTokenStore())
        await XCTAssertThrowsProblem(.rejected) { try await auth.redeem(code: "c", verifier: "v") }
        let denied = SpotifyAuth(config: config, http: ScriptedHTTP([("{}", 400)]), store: MemoryTokenStore())
        await XCTAssertThrowsProblem(.denied) { try await denied.redeem(code: "c", verifier: "v") }
    }

    func testRefreshesNearExpiryAndKeepsOrRotatesRefreshToken() async throws {
        let store = MemoryTokenStore()
        try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start.addingTimeInterval(30)))
        let http = ScriptedHTTP([(tokenJSON("a1"), 200), (tokenJSON("a2", refresh: "r2"), 200)])
        let auth = SpotifyAuth(config: config, http: http, store: store, now: { fixedStart })
        _ = try await auth.restore()
        let first = try await auth.accessToken()
        XCTAssertEqual(first, "a1")
        XCTAssertEqual(store.current?.refreshToken, "r0")
        XCTAssertTrue(http.forms[0].contains("refresh_token=r0"))
        let second = try await auth.accessToken(rejected: "a1")
        XCTAssertEqual(second, "a2")
        XCTAssertEqual(store.current?.refreshToken, "r2")
        // A 401 for a token that was already replaced doesn't refresh again.
        let third = try await auth.accessToken(rejected: "a1")
        XCTAssertEqual(third, "a2")
        XCTAssertEqual(http.requests.count, 2)
    }

    func testRefusedRefreshSignsOut() async throws {
        let store = MemoryTokenStore()
        try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start))
        let auth = SpotifyAuth(config: config, http: ScriptedHTTP([(#"{"error":"invalid_grant"}"#, 400)]), store: store, now: { fixedStart })
        _ = try await auth.restore()
        await XCTAssertThrowsProblem(.expired) { _ = try await auth.accessToken() }
        XCTAssertNil(store.current)
        let signedIn = await auth.signedIn
        XCTAssertFalse(signedIn)
    }

    func testServerErrorsKeepTheSignIn() async throws {
        let store = MemoryTokenStore()
        try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start))
        let auth = SpotifyAuth(config: config, http: ScriptedHTTP([("", 503)]), store: store, now: { fixedStart })
        _ = try await auth.restore()
        await XCTAssertThrowsProblem(.network) { _ = try await auth.accessToken() }
        XCTAssertNotNil(store.current)
    }

    func testUnreadableStoreIsWiped() async throws {
        let store = MemoryTokenStore()
        try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start))
        store.failReads = true
        let auth = SpotifyAuth(config: config, http: ScriptedHTTP([]), store: store)
        await XCTAssertThrowsProblem(.storage) { _ = try await auth.restore() }
        store.failReads = false
        XCTAssertNil(store.current)
    }

    func testSignOutDeletesTokens() async throws {
        let store = MemoryTokenStore()
        let auth = SpotifyAuth(config: config, http: ScriptedHTTP([(tokenJSON("a1", refresh: "r1"), 200)]), store: store)
        try await auth.redeem(code: "c", verifier: "v")
        try await auth.signOut()
        XCTAssertNil(store.current)
        await XCTAssertThrowsProblem(.signedOut) { _ = try await auth.accessToken() }
    }

    func testLibraryPagesDecodeAndRetryAfter401() async throws {
        let store = MemoryTokenStore()
        try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start.addingTimeInterval(3600)))
        let playlists = #"""
        {"items":[
          {"uri":"spotify:playlist:abc123","name":"Road","owner":{"display_name":"Sam"},"items":{"total":12},
           "images":[{"url":"http://i.scdn.co/image/x"},{"url":"https://i.scdn.co/image/y"}],
           "external_urls":{"spotify":"https://open.spotify.com/playlist/abc123"}},
          {"uri":"spotify:album:wrongkind","name":"Nope"},
          {"uri":"spotify:playlist:def","name":"Old","tracks":{"total":1},"images":null,
           "external_urls":{"spotify":"https://evil.example/playlist/def"}},
          null
        ],"next":"https://api.spotify.com/v1/me/playlists?offset=50&limit=50"}
        """#
        let http = ScriptedHTTP([("", 401), (tokenJSON("a1"), 200), (playlists, 200)])
        let auth = SpotifyAuth(config: config, http: http, store: store, now: { fixedStart })
        _ = try await auth.restore()
        let page = try await SpotifyLibrary(auth: auth, http: http).page(.playlists)
        XCTAssertEqual(page.items.map(\.title), ["Road", "Old"])
        XCTAssertEqual(page.items[0].subtitle, "Sam · 12 songs")
        XCTAssertEqual(page.items[0].artwork?.absoluteString, "https://i.scdn.co/image/y")
        XCTAssertEqual(page.items[1].subtitle, "1 song")
        XCTAssertNil(page.items[1].artwork)
        XCTAssertEqual(page.items[1].webURL.absoluteString, "https://open.spotify.com/playlist/def")
        XCTAssertEqual(page.next?.absoluteString, "https://api.spotify.com/v1/me/playlists?offset=50&limit=50")
        XCTAssertEqual(http.requests[0].value(forHTTPHeaderField: "Authorization"), "Bearer a0")
        XCTAssertEqual(http.requests[2].value(forHTTPHeaderField: "Authorization"), "Bearer a1")
    }

    func testLikedSongsAndAlbumsDecode() throws {
        let songs = #"""
        {"items":[{"track":{"uri":"spotify:track:t1","name":"Song","explicit":true,
          "artists":[{"name":"A"},{"name":"B"}],"album":{"images":[{"url":"https://i.scdn.co/image/z"}]}}}],"next":null}
        """#
        let songPage = try XCTUnwrap(SpotifyJSON.page(Data(songs.utf8), shelf: .likedSongs))
        XCTAssertEqual(songPage.items.first?.subtitle, "A, B")
        XCTAssertEqual(songPage.items.first?.explicit, true)
        XCTAssertEqual(songPage.items.first?.webURL.absoluteString, "https://open.spotify.com/track/t1")
        XCTAssertNil(songPage.next)
        let albums = #"{"items":[{"album":{"uri":"spotify:album:al","name":"LP","artists":[{"name":"C"}]}}],"next":"https://evil.example/v1/me/albums"}"#
        let albumPage = try XCTUnwrap(SpotifyJSON.page(Data(albums.utf8), shelf: .albums))
        XCTAssertEqual(albumPage.items.first?.title, "LP")
        XCTAssertNil(albumPage.next)
        XCTAssertNil(SpotifyJSON.page(Data("not json".utf8), shelf: .albums))
    }

    func testWebErrorsMapToProblems() async throws {
        for (status, problem) in [(403, SpotifyProblem.notAllowed), (429, .busy), (500, .rejected)] {
            let store = MemoryTokenStore()
            try store.write(SpotifyTokens(accessToken: "a0", refreshToken: "r0", expiresAt: start.addingTimeInterval(3600)))
            let http = ScriptedHTTP([("", status)])
            let auth = SpotifyAuth(config: config, http: http, store: store, now: { fixedStart })
            _ = try await auth.restore()
            await XCTAssertThrowsProblem(problem) { _ = try await SpotifyLibrary(auth: auth, http: http).page(.albums) }
        }
        XCTAssertFalse(SpotifyJSON.isArtwork(URL(string: "https://i.scdn.co.evil.example/x")!))
        XCTAssertTrue(SpotifyJSON.isArtwork(URL(string: "https://image-cdn-ak.spotifycdn.com/x")!))
    }
}

func XCTAssertThrowsProblem(
    _ expected: SpotifyProblem, file: StaticString = #filePath, line: UInt = #line, _ body: () async throws -> Void
) async {
    do {
        try await body()
        XCTFail("expected \(expected)", file: file, line: line)
    } catch let problem as SpotifyProblem {
        XCTAssertEqual(problem, expected, file: file, line: line)
    } catch {
        XCTFail("unexpected \(error)", file: file, line: line)
    }
}
