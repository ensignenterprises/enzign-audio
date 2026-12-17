import EnzignCore
import Foundation
import Observation

/**
 * Spotify on this device (ADR 0017): sign-in with PKCE, the user's library pages and
 * sign-out. The phone talks to Spotify directly; tokens stay in this device's Keychain
 * and never reach the user's server or us. Only built when the app has a client ID.
 */
@MainActor
@Observable
final class SpotifyModel {
    enum Account {
        case restoring
        case signedOut
        case signingIn
        case signedIn
    }

    let remote: SpotifyRemote
    private(set) var account: Account = .restoring
    private(set) var problem: SpotifyProblem?
    private(set) var shelves: [SpotifyShelf: SpotifyShelfModel] = [:]

    @ObservationIgnored private let config: SpotifyConfig
    @ObservationIgnored private let auth: SpotifyAuth
    @ObservationIgnored private let library: SpotifyLibrary
    @ObservationIgnored private var restored = false

    init(config: SpotifyConfig) {
        let http = SpotifyURLSession()
        self.config = config
        auth = SpotifyAuth(config: config, http: http, store: KeychainSpotifyStore())
        remote = SpotifyRemote(config: config, auth: auth)
        library = SpotifyLibrary(auth: auth, http: http)
        remote.ended = { [weak self] in self?.ended($0) }
    }

    /** The model for the client ID this build was made with, or nil when Spotify is off. */
    static func fromBundle(_ bundle: Bundle = .main) -> SpotifyModel? {
        SpotifyConfig.parse(bundle.object(forInfoDictionaryKey: "EnzignSpotifyClientID") as? String).map(SpotifyModel.init)
    }

    /** Loads the saved sign-in once per launch. */
    func restore() async {
        guard !restored else { return }
        restored = true
        do {
            account = try await auth.restore() ? .signedIn : .signedOut
        } catch {
            problem = .storage
            account = .signedOut
        }
        if account == .signedIn { makeShelves() }
    }

    func signIn() async {
        guard account == .signedOut else { return }
        problem = nil
        account = .signingIn
        // A fresh verifier and state for every attempt; both are dropped when it ends.
        let attempt = SpotifyAttempt.random()
        let url = config.authorizeURL(state: attempt.state, challenge: SpotifyPkce.challenge(attempt.verifier))
        switch await WebSignIn.run(url: url, callbackScheme: SpotifyConfig.callbackScheme) {
        case .cancelled:
            account = .signedOut
        case .failed:
            fail(.network)
        case let .callback(returned):
            switch SpotifyCallback.parse(returned, expectedState: attempt.state) {
            case let .code(code):
                do {
                    try await auth.redeem(code: code, verifier: attempt.verifier)
                    account = .signedIn
                    makeShelves()
                } catch {
                    fail(error as? SpotifyProblem ?? .rejected)
                }
            case .denied:
                fail(.denied)
            case .invalid:
                fail(.rejected)
            }
        }
    }

    /** Forgets this device's tokens. Access stays granted on Spotify's side until the user removes it there. */
    func signOut() async {
        remote.signOut()
        shelves = [:]
        account = .signedOut
        do { try await auth.signOut() } catch { problem = .storage }
    }

    /** Called when Spotify ended the sign-in while a page loaded. */
    fileprivate func ended(_ reason: SpotifyProblem?) {
        guard account == .signedIn else { return }
        remote.signOut()
        shelves = [:]
        problem = reason
        account = .signedOut
        // The page shows signed out, so no tokens may stay behind for the next launch to restore.
        Task {
            do { try await auth.signOut() } catch { problem = .storage }
        }
    }

    private func fail(_ reason: SpotifyProblem) {
        problem = reason
        account = .signedOut
    }

    private func makeShelves() {
        var made: [SpotifyShelf: SpotifyShelfModel] = [:]
        for shelf in SpotifyShelf.allCases {
            made[shelf] = SpotifyShelfModel(shelf: shelf, library: library) { [weak self] in self?.ended($0) }
        }
        shelves = made
    }
}

/** One tab of the Spotify page, loaded a page of 50 at a time and never stored. */
@MainActor
@Observable
final class SpotifyShelfModel {
    private(set) var items: [SpotifyItem] = []
    private(set) var loading = false
    private(set) var problem: SpotifyProblem?
    private(set) var finished = false

    @ObservationIgnored private let shelf: SpotifyShelf
    @ObservationIgnored private let library: SpotifyLibrary
    @ObservationIgnored private let ended: (SpotifyProblem?) -> Void
    @ObservationIgnored private var next: URL?
    @ObservationIgnored private var started = false

    init(shelf: SpotifyShelf, library: SpotifyLibrary, ended: @escaping (SpotifyProblem?) -> Void) {
        self.shelf = shelf
        self.library = library
        self.ended = ended
    }

    func loadMore() async {
        guard !loading, !finished, problem == nil else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await library.page(shelf, next: started ? next : nil)
            started = true
            // The same item can sit on two pages if the library changed in between.
            let known = Set(items.map(\.id))
            items += page.items.filter { !known.contains($0.id) }
            next = page.next
            finished = page.next == nil
            problem = nil
        } catch let failure as SpotifyProblem where failure == .expired || failure == .signedOut {
            // A refused refresh means Spotify ended it; otherwise the user signed out meanwhile.
            ended(failure == .expired ? .expired : nil)
        } catch {
            problem = error as? SpotifyProblem ?? .network
        }
    }

    func retry() async {
        problem = nil
        await loadMore()
    }
}

extension SpotifyProblem {
    var message: String {
        switch self {
        case .denied: "Spotify didn’t allow the sign-in. While Enzign Archive is in development, only accounts on its tester list can sign in."
        case .network: "Couldn’t reach Spotify. Check your connection and try again."
        case .rejected: "Spotify answered in a way Enzign Archive couldn’t use. Try again."
        case .expired: "Spotify ended your sign-in. Sign in again to see your library."
        case .notAllowed: "Spotify says this account isn’t on Enzign Archive’s tester list yet."
        case .busy: "Spotify is busy right now. Try again in a minute."
        case .signedOut: "Sign in to Spotify to see your library."
        case .storage: "Couldn’t read or save your Spotify sign-in on this device. Try again."
        }
    }
}
