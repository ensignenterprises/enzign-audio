@testable import EnzignArchive
import MusicKit
import XCTest

@MainActor
private final class MusicAccount {
    let suite = "AppleMusicTests.\(UUID().uuidString)"
    lazy var defaults = UserDefaults(suiteName: suite)!
    let player = FakeAppleMusicPlayer()
    var status = MusicAuthorization.Status.authorized
    var subscribed = true
    var checks = 0
    var libraries = 0
    var terms: [String] = []
    var queued: [String] = []

    deinit { UserDefaults.standard.removePersistentDomain(forName: suite) }

    func song(_ name: String, available: Bool = true) -> AppleMusicCatalogSong {
        let enqueue: @MainActor () -> Void = { self.queued.append(name) }
        return AppleMusicCatalogSong(
            id: name, title: name, subtitle: "Synthetic artist", artwork: nil, explicit: false,
            enqueue: available ? enqueue : nil
        )
    }

    func model(_ configure: (inout AppleMusicRequests) -> Void = { _ in }) -> AppleMusicModel {
        var requests = AppleMusicRequests(
            status: { self.status },
            authorize: { self.status },
            canPlay: { self.checks += 1; return self.subscribed },
            playlists: { self.libraries += 1; return [] },
            albums: { [] },
            search: { term in
                self.terms.append(term)
                return [self.song(term), self.song("Unavailable", available: false)]
            }
        )
        configure(&requests)
        return AppleMusicModel(requests: requests, player: player, defaults: defaults)
    }
}

@MainActor
final class AppleMusicModelTests: XCTestCase {
    private func eventually(_ what: String, until done: () -> Bool) async throws {
        for _ in 0 ..< 500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(done(), what)
    }

    private func results(_ model: AppleMusicModel) -> [String]? {
        if case .results(let songs) = model.catalog { songs.map(\.title) } else { nil }
    }

    private func search(_ model: AppleMusicModel, _ term: String) async throws {
        model.editQuery(term)
        model.search()
        try await eventually("results") { self.results(model) != nil }
    }

    func testSubscriberWithAnEmptyLibraryCanSearchAndPlayOnlyTheTappedSong() async throws {
        let account = MusicAccount()
        let model = account.model()
        var takeovers = 0
        model.pauseOtherPlayback = { takeovers += 1 }
        account.player.answers = [{ account.player.isPlaying = true }]
        await model.load()
        XCTAssertTrue(model.playlists.isEmpty && model.albums.isEmpty)
        XCTAssertEqual(model.canPlay, true)
        model.editQuery(" \n ")
        model.search()
        try await search(model, "  Test song\n")
        XCTAssertEqual(account.terms, ["Test song"])
        XCTAssertEqual(results(model), ["Test song", "Unavailable"])
        model.editQuery(model.query)
        XCTAssertEqual(results(model), ["Test song", "Unavailable"])
        model.playCatalogSong(id: "Unavailable")
        XCTAssertEqual(takeovers, 0)
        model.playCatalogSong(id: "Test song")
        try await eventually("playing") { model.playback.state == .started }
        XCTAssertEqual(account.queued, ["Test song"])
        XCTAssertEqual(account.player.shuffleModes, [false])
        XCTAssertEqual(takeovers, 1)
        model.disconnect()
        XCTAssertFalse(account.player.isPlaying)
        XCTAssertEqual(model.playback.state, .idle)
        XCTAssertEqual(model.playback.title, "")
        XCTAssertTrue(model.query.isEmpty)
        XCTAssertNil(results(model))
        XCTAssertNil(model.canPlay)
    }

    func testCatalogIsIndependentOfLibraryFailureAndRefreshesSubscription() async throws {
        let account = MusicAccount()
        account.subscribed = false
        let model = account.model { requests in
            requests.playlists = { throw NSError(domain: "Synthetic", code: 1) }
        }
        await model.load()
        XCTAssertEqual(model.libraryProblem, .failed)
        XCTAssertEqual(model.subscriptionProblem, .noSubscription)
        try await search(model, "One")
        model.playCatalogSong(id: "One")
        XCTAssertTrue(account.queued.isEmpty)
        account.subscribed = true
        await model.load(force: true)
        XCTAssertNil(model.subscriptionProblem)
        model.playCatalogSong(id: "One")
        XCTAssertEqual(account.queued, ["One"])
        account.subscribed = false
        await model.load(force: true)
        model.playback.retry()
        XCTAssertEqual(account.queued, ["One"])
        XCTAssertEqual(model.playback.state, .idle)
    }

    func testOnlyALostSubscriptionStopsACatalogSong() async throws {
        let account = MusicAccount()
        var changed: (@MainActor (Bool) -> Void)?
        var offline = false
        let model = account.model { requests in
            requests.observeSubscription = { changed = $0 }
            requests.canPlay = {
                if offline { throw NSError(domain: "Synthetic", code: 4) }
                return true
            }
        }
        await model.load()
        try await search(model, "One")
        model.playCatalogSong(id: "One")
        let update = try XCTUnwrap(changed)
        update(false)
        XCTAssertEqual(model.subscriptionProblem, .noSubscription)
        model.playback.retry()
        model.playback.togglePlay()
        XCTAssertEqual(model.playback.state, .idle)
        XCTAssertEqual(account.queued, ["One"])

        update(true)
        account.player.answers = [{ account.player.isPlaying = true }]
        model.playCatalogSong(id: "One")
        try await eventually("playing") { model.playback.state == .started }
        let stops = account.player.stops
        offline = true
        await model.load(force: true)
        XCTAssertEqual(model.subscriptionProblem, .failed)
        XCTAssertTrue(account.player.isPlaying)
        XCTAssertEqual(account.player.stops, stops)
        XCTAssertEqual(model.playback.state, .started)
        XCTAssertEqual(model.playback.title, "One")
        update(false)
        XCTAssertFalse(account.player.isPlaying)
        XCTAssertEqual(model.playback.state, .idle)
        XCTAssertEqual(account.queued, ["One", "One"])
        model.disconnect()
        update(true)
        XCTAssertNil(model.canPlay)
    }

    func testSearchFailureCanRetryAndEmptyResultsClearOnEdit() async throws {
        let account = MusicAccount()
        var attempts = 0
        let model = account.model { requests in
            requests.search = { _ in
                attempts += 1
                if attempts == 1 { throw NSError(domain: "Synthetic", code: 2) }
                return []
            }
        }
        model.editQuery("Unknown")
        model.search()
        try await eventually("failed") {
            if case .failed(.failed) = model.catalog { return true }
            return false
        }
        model.search()
        try await eventually("empty results") { self.results(model) == [] }
        model.editQuery("")
        if case .idle = model.catalog {} else { XCTFail("Old results persisted") }
    }

    func testAnEarlierSearchCannotOverwriteNewResultsEvenIfTheTextMatchesAgain() async throws {
        let account = MusicAccount()
        var first: CheckedContinuation<Void, Never>?
        var cancelled = false
        let model = account.model { requests in
            requests.search = { _ in
                if first != nil { return [account.song("New")] }
                await withCheckedContinuation { first = $0 }
                cancelled = Task.isCancelled
                return [account.song("Old")]
            }
        }
        model.editQuery("Same")
        model.search()
        try await eventually("waiting") { first != nil }
        model.editQuery("")
        try await search(model, "Same")
        first?.resume()
        try await eventually("cancelled") { cancelled }
        XCTAssertEqual(results(model), ["New"])
        model.editQuery("Next")
        model.playCatalogSong(id: "New")
        XCTAssertTrue(account.queued.isEmpty)
    }

    func testDisconnectCancelsPendingWorkAndPersistsUntilExplicitReconnect() async throws {
        let account = MusicAccount()
        var permission: CheckedContinuation<Void, Never>?
        var library: CheckedContinuation<Void, Never>?
        var catalog: CheckedContinuation<Void, Never>?
        var cancelled = 0
        let model = account.model { requests in
            requests.canPlay = {
                await withCheckedContinuation { permission = $0 }
                if Task.isCancelled { cancelled += 1 }
                return true
            }
            requests.playlists = {
                await withCheckedContinuation { library = $0 }
                if Task.isCancelled { cancelled += 1 }
                throw NSError(domain: "Synthetic", code: 3)
            }
            requests.search = { _ in
                await withCheckedContinuation { catalog = $0 }
                if Task.isCancelled { cancelled += 1 }
                return [account.song("Forgotten")]
            }
        }
        let load = Task { await model.load() }
        model.editQuery("Forgotten")
        model.search()
        try await eventually("all requests started") { permission != nil && library != nil && catalog != nil }
        model.disconnect()
        permission?.resume()
        library?.resume()
        catalog?.resume()
        await load.value
        try await eventually("all cancelled") { cancelled == 3 }
        XCTAssertNil(model.canPlay)
        XCTAssertNil(model.libraryProblem)
        XCTAssertNil(model.subscriptionProblem)
        XCTAssertFalse(model.loading)
        XCTAssertTrue(model.query.isEmpty)
        XCTAssertNil(results(model))
        let reopened = account.model()
        await reopened.load(force: true)
        XCTAssertFalse(reopened.authorized)
        XCTAssertEqual(account.checks, 0)
        XCTAssertEqual(account.libraries, 0)
        reopened.requestAccess()
        try await eventually("connected") { reopened.canPlay == true }
        XCTAssertTrue(account.model().authorized)
    }

    func testDisconnectWhileAuthorizationIsPendingIgnoresEvenAGrant() async throws {
        let account = MusicAccount()
        account.status = .notDetermined
        var answer: CheckedContinuation<Void, Never>?
        var cancelled = false
        let model = account.model { requests in
            requests.authorize = {
                await withCheckedContinuation { answer = $0 }
                cancelled = Task.isCancelled
                account.status = .authorized
                return .authorized
            }
        }
        model.requestAccess()
        try await eventually("prompt shown") { answer != nil }
        model.disconnect()
        answer?.resume()
        try await eventually("cancelled") { cancelled }
        await model.load()
        XCTAssertFalse(model.requesting)
        XCTAssertFalse(model.authorized)
        XCTAssertEqual(account.checks, 0)
    }

    func testSettingsChangesAreReflectedBeforeAnyRequestOrPlayback() async throws {
        let account = MusicAccount()
        account.status = .denied
        let model = account.model()
        await model.load()
        XCTAssertEqual(model.accessProblem, .denied)
        XCTAssertEqual(account.libraries, 0)
        account.status = .authorized
        await model.load()
        XCTAssertNil(model.accessProblem)
        try await search(model, "One")
        account.status = .restricted
        model.playCatalogSong(id: "One")
        XCTAssertEqual(model.accessProblem, .restricted)
        XCTAssertTrue(account.queued.isEmpty)
        XCTAssertTrue(model.query.isEmpty)
        XCTAssertNil(model.canPlay)
        XCTAssertEqual(account.player.stops, 1)
        account.status = .authorized
        await model.load()
        XCTAssertEqual(account.libraries, 2)
    }

    func testRevokedTokenDuringPlaybackCannotOfferAStaleRetry() async throws {
        let account = MusicAccount()
        let model = account.model()
        account.player.answers = [{ throw MusicTokenRequestError.userTokenRevoked }]
        await model.load()
        try await search(model, "One")
        model.playCatalogSong(id: "One")
        try await eventually("revoked") { model.accessProblem == .denied }
        XCTAssertFalse(model.authorized)
        XCTAssertTrue(model.query.isEmpty)
        XCTAssertNil(results(model))
        XCTAssertEqual(model.playback.state, .idle)
        model.playback.retry()
        XCTAssertEqual(account.queued, ["One"])
    }

    func testSignOutDuringRefreshClearsSearchAndRequiresReconnection() async throws {
        let account = MusicAccount()
        var signedIn = true
        let model = account.model { requests in
            requests.canPlay = {
                guard signedIn else { throw MusicTokenRequestError.userNotSignedIn }
                return true
            }
        }
        await model.load()
        try await search(model, "One")
        signedIn = false
        await model.load(force: true)
        XCTAssertFalse(model.authorized)
        XCTAssertEqual(model.accessProblem, .notSignedIn)
        XCTAssertNil(model.canPlay)
        XCTAssertNil(results(model))
        signedIn = true
        model.requestAccess()
        try await eventually("signed in") { model.canPlay == true }
        XCTAssertTrue(model.authorized)
        XCTAssertNil(model.accessProblem)
    }

    func testRefreshSupersedesOldSubscriptionAndLibraryResponses() async throws {
        let account = MusicAccount()
        var subscription: CheckedContinuation<Void, Never>?
        var library: CheckedContinuation<Void, Never>?
        var cancelled = 0
        let model = account.model { requests in
            requests.canPlay = {
                if subscription != nil { return false }
                await withCheckedContinuation { subscription = $0 }
                if Task.isCancelled { cancelled += 1 }
                return true
            }
            requests.playlists = {
                if library != nil { return [] }
                await withCheckedContinuation { library = $0 }
                if Task.isCancelled { cancelled += 1 }
                throw MusicTokenRequestError.userTokenRevoked
            }
        }
        let old = Task { await model.load() }
        try await eventually("loading") { subscription != nil && library != nil }
        await model.load(force: true)
        subscription?.resume()
        library?.resume()
        await old.value
        try await eventually("superseded") { cancelled == 2 }
        XCTAssertTrue(model.authorized)
        XCTAssertEqual(model.canPlay, false)
        XCTAssertEqual(model.subscriptionProblem, .noSubscription)
        XCTAssertNil(model.libraryProblem)
        XCTAssertFalse(model.loading)
    }
}
