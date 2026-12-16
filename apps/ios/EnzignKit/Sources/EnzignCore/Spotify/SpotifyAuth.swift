import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/** Sends one HTTPS request and returns the body and status code. Never follows redirects. */
public protocol SpotifyHTTP: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, Int)
}

/** Where this device keeps its Spotify sign-in: the Keychain in the app, memory in tests. */
public protocol SpotifyTokenStore: Sendable {
    func read() throws -> SpotifyTokens?
    func write(_ tokens: SpotifyTokens) throws
    func clear() throws
}

/**
 * Holds the Spotify sign-in (ADR 0017): redeems a code with its PKCE verifier, refreshes
 * the access token a minute before expiry or after a 401, saves rotated refresh tokens,
 * and forgets everything on sign-out. Every save checks that no sign-out happened while
 * the request was out, so a late answer can't sign the user back in.
 */
public actor SpotifyAuth {
    private let config: SpotifyConfig
    private let http: SpotifyHTTP
    private let store: SpotifyTokenStore
    private let now: @Sendable () -> Date
    private var tokens: SpotifyTokens?
    /** Bumped by every sign-in and sign-out, so answers to older requests are dropped. */
    private var generation = 0
    private var refreshing: Task<SpotifyTokens, Error>?

    public init(config: SpotifyConfig, http: SpotifyHTTP, store: SpotifyTokenStore, now: @escaping @Sendable () -> Date = Date.init) {
        self.config = config
        self.http = http
        self.store = store
        self.now = now
    }

    /** Loads a saved sign-in. An unreadable one is deleted, and the user signs in again. */
    public func restore() throws -> Bool {
        do {
            tokens = try store.read()
            return tokens != nil
        } catch {
            tokens = nil
            try? store.clear()
            throw SpotifyProblem.storage
        }
    }

    public var signedIn: Bool { tokens != nil }

    /** Redeems the authorization [code] from the redirect and saves the tokens. */
    public func redeem(code: String, verifier: String) async throws {
        generation += 1
        let started = generation
        let data = try await post(config.exchangeForm(code: code, verifier: verifier), refusal: .denied)
        guard started == generation else { throw SpotifyProblem.signedOut }
        guard let fresh = SpotifyTokens.parse(data, now: now(), previousRefresh: nil) else { throw SpotifyProblem.rejected }
        try save(fresh)
    }

    /**
     * A usable access token, refreshed first when it is about to expire. Pass the token a
     * request was refused with as [rejected] to refresh it, unless another call already did.
     */
    public func accessToken(rejected: String? = nil) async throws -> String {
        guard let current = tokens else { throw SpotifyProblem.signedOut }
        let stale = rejected.map { $0 == current.accessToken } ?? current.needsRefresh(at: now())
        if !stale { return current.accessToken }
        return try await refresh().accessToken
    }

    /** Deletes this device's tokens at once, even while a refresh is out. */
    public func signOut() throws {
        generation += 1
        refreshing?.cancel()
        refreshing = nil
        tokens = nil
        do { try store.clear() } catch { throw SpotifyProblem.storage }
    }

    private func refresh() async throws -> SpotifyTokens {
        if let refreshing {
            let fresh = try await refreshing.value
            guard tokens != nil else { throw SpotifyProblem.signedOut }
            return fresh
        }
        guard let current = tokens else { throw SpotifyProblem.signedOut }
        let started = generation
        let form = config.refreshForm(refreshToken: current.refreshToken)
        let task = Task { () throws -> SpotifyTokens in
            let data = try await self.post(form, refusal: .expired)
            guard let fresh = SpotifyTokens.parse(data, now: self.now(), previousRefresh: current.refreshToken) else {
                throw SpotifyProblem.rejected
            }
            return fresh
        }
        refreshing = task
        defer { if started == generation { refreshing = nil } }
        do {
            let fresh = try await task.value
            guard started == generation else { throw SpotifyProblem.signedOut }
            try save(fresh)
            return fresh
        } catch SpotifyProblem.expired {
            // Spotify refused the refresh token: the sign-in is over.
            if started == generation { try? signOut() }
            throw SpotifyProblem.expired
        }
    }

    private func save(_ fresh: SpotifyTokens) throws {
        do { try store.write(fresh) } catch {
            tokens = nil
            try? store.clear()
            throw SpotifyProblem.storage
        }
        tokens = fresh
    }

    /** Posts [form] to the token endpoint. A 400 or 401 is [refusal]; anything else unexpected is network or rejected. */
    private func post(_ form: Data, refusal: SpotifyProblem) async throws -> Data {
        var request = URLRequest(url: SpotifyConfig.tokenURL, timeoutInterval: 30)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = form
        let (data, status): (Data, Int)
        do { (data, status) = try await http.send(request) } catch { throw SpotifyProblem.network }
        switch status {
        case 200: return data
        case 400, 401: throw refusal
        case 429: throw SpotifyProblem.busy
        case 500...: throw SpotifyProblem.network
        default: throw SpotifyProblem.rejected
        }
    }
}
