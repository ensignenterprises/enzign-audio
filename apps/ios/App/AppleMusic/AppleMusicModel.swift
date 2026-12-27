import Combine
import Foundation
import MusicKit
import Observation
import UIKit

/**
 * Apple Music through MusicKit (ADR 0017). Apple signs the developer token for this
 * app's bundle ID itself once the MusicKit App Service is on for the App ID, so there's
 * no key in the app or the repo. The user's library is read on the device and played
 * with the app's own MusicKit player; nothing reaches the user's server.
 */
@MainActor
@Observable
final class AppleMusicModel {
    enum Problem {
        case denied
        case restricted
        case noSubscription
        /** Apple refused the developer token: MusicKit isn't enabled for this App ID. */
        case notSetUp
        case notSignedIn
        case privacy
        case failed
    }

    enum Shelf: Hashable {
        case playlists
        case albums
    }

    enum Catalog {
        case idle
        case searching
        case results([AppleMusicCatalogSong])
        case failed(Problem)
    }

    private(set) var status: MusicAuthorization.Status
    private(set) var disconnected: Bool
    private var tokenProblem: Problem?
    private(set) var requesting = false
    private(set) var canPlay: Bool?
    private(set) var subscriptionProblem: Problem?
    private(set) var libraryProblem: Problem?
    private(set) var loading = false
    private(set) var playlists: [MusicKit.Playlist] = []
    private(set) var albums: [MusicKit.Album] = []
    private(set) var query = ""
    private(set) var catalog: Catalog = .idle

    private static let disconnectedKey = "appleMusic.disconnected"
    private let defaults: UserDefaults
    private let requests: AppleMusicRequests
    private let player: AppleMusicPlayer
    @ObservationIgnored private var playlistBatch: MusicItemCollection<MusicKit.Playlist>?
    @ObservationIgnored private var albumBatch: MusicItemCollection<MusicKit.Album>?
    @ObservationIgnored private var watchers = Set<AnyCancellable>()
    @ObservationIgnored private var accessTask: Task<Void, Never>?
    @ObservationIgnored private var subscriptionUpdates: Task<Void, Never>?
    @ObservationIgnored private var subscriptionTask: Task<Void, Never>?
    @ObservationIgnored private var libraryTask: Task<Void, Never>?
    @ObservationIgnored private var searchTask: Task<Void, Never>?

    @ObservationIgnored private(set) lazy var playback = AppleMusicPlayback(player: player) { [weak self] error in
        if let error { _ = self?.requestProblem(for: error) }
        return AppleMusicModel.playFailure(for: error, canPlay: self?.canPlay ?? true)
    }

    var pauseOtherPlayback: () -> Void {
        get { playback.pauseOthers }
        set { playback.pauseOthers = newValue }
    }

    static func fromBundle(_ bundle: Bundle = .main) -> AppleMusicModel? {
        guard (bundle.object(forInfoDictionaryKey: "EnzignAppleMusicEnabled") as? String)?.uppercased() == "YES" else { return nil }
        let model = AppleMusicModel(requests: .musicKit, player: MusicKitPlayer(), defaults: .standard)
        // objectWillChange fires before the change lands. Read the new state on the next turn.
        ApplicationMusicPlayer.shared.state.objectWillChange.sink { [weak model] _ in
            Task { @MainActor in
                guard let model, model.player.isPlaying else { return }
                if model.checkAccess() { model.playback.playerChanged() }
                else if model.player.isPlaying { model.player.stopAndClearQueue() }
            }
        }.store(in: &model.watchers)
        // Permission can change in Settings even while a song or a nested playlist is open.
        NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification).sink { [weak model] _ in
            Task { @MainActor in
                guard let model, !model.requesting else { return }
                model.checkAccess()
                if model.authorized, model.subscriptionTask != nil { model.checkSubscription() }
            }
        }.store(in: &model.watchers)
        return model
    }

    init(requests: AppleMusicRequests, player: AppleMusicPlayer, defaults: UserDefaults) {
        self.requests = requests
        self.player = player
        self.defaults = defaults
        status = requests.status()
        disconnected = defaults.bool(forKey: Self.disconnectedKey)
    }

    var authorized: Bool { !disconnected && status == .authorized && tokenProblem == nil }

    var accessProblem: Problem? {
        switch status {
        case .denied: .denied
        case .restricted: .restricted
        default: tokenProblem
        }
    }

    @discardableResult
    func checkAccess() -> Bool {
        let current = requests.status()
        guard current != status else { return authorized }
        let wasAuthorized = authorized
        status = current
        tokenProblem = nil
        if wasAuthorized && !authorized { clearSession() }
        return authorized
    }

    func requestAccess() {
        guard !requesting, !authorized else { return }
        requesting = true
        accessTask = Task {
            guard !Task.isCancelled else { return }
            let response = await requests.authorize()
            guard !Task.isCancelled else { return }
            requesting = false
            status = response
            tokenProblem = nil
            guard response == .authorized else { return }
            disconnected = false
            defaults.removeObject(forKey: Self.disconnectedKey)
            await load()
        }
    }

    /** MusicKit owns the system permission. Remember this local choice even if iOS still grants access. */
    func disconnect() {
        disconnected = true
        defaults.set(true, forKey: Self.disconnectedKey)
        clearSession()
    }

    private func clearSession() {
        accessTask?.cancel()
        accessTask = nil
        libraryTask?.cancel()
        libraryTask = nil
        subscriptionTask?.cancel()
        subscriptionTask = nil
        subscriptionUpdates?.cancel()
        subscriptionUpdates = nil
        requesting = false
        loading = false
        canPlay = nil
        subscriptionProblem = nil
        libraryProblem = nil
        playlistBatch = nil
        albumBatch = nil
        playlists = []
        albums = []
        editQuery("")
        playback.reset()
    }

    /** The library can be empty or unavailable even when catalog playback is allowed. */
    private func checkSubscription() {
        if subscriptionUpdates == nil, let observe = requests.observeSubscription {
            subscriptionUpdates = Task { [weak self] in
                await observe { [weak self] allowed in
                    guard !Task.isCancelled, let self, self.checkAccess() else { return }
                    self.subscriptionTask?.cancel()
                    self.applySubscription(allowed)
                }
            }
        }
        subscriptionTask?.cancel()
        canPlay = nil
        subscriptionProblem = nil
        subscriptionTask = Task {
            guard !Task.isCancelled else { return }
            do {
                let allowed = try await requests.canPlay()
                guard !Task.isCancelled, checkAccess() else { return }
                applySubscription(allowed)
            } catch {
                guard let problem = requestProblem(for: error) else { return }
                // No answer isn't a lost subscription, so what is playing goes on.
                canPlay = nil
                subscriptionProblem = problem
            }
        }
    }

    private func applySubscription(_ allowed: Bool) {
        canPlay = allowed
        subscriptionProblem = allowed ? nil : .noSubscription
        if !allowed, playback.requiresSubscription { playback.reset() }
    }

    func load(force: Bool = false) async {
        guard checkAccess(), !requesting else { return }
        if force || subscriptionTask == nil { checkSubscription() }
        guard force || (!loading && playlistBatch == nil) else { return }
        libraryTask?.cancel()
        loading = true
        libraryProblem = nil
        libraryTask = Task {
            guard !Task.isCancelled else { return }
            do {
                let firstPlaylists = try await requests.playlists()
                guard !Task.isCancelled, checkAccess() else { return }
                let firstAlbums = try await requests.albums()
                guard !Task.isCancelled, checkAccess() else { return }
                playlistBatch = firstPlaylists
                playlists = Array(firstPlaylists)
                albumBatch = firstAlbums
                albums = Array(firstAlbums)
            } catch {
                guard let problem = requestProblem(for: error) else { return }
                libraryProblem = problem
            }
            loading = false
        }
        await libraryTask?.value
        await subscriptionTask?.value
    }

    func loadMore(_ shelf: Shelf) {
        guard checkAccess(), !loading else { return }
        let hasMore = shelf == .playlists ? playlistBatch?.hasNextBatch : albumBatch?.hasNextBatch
        guard hasMore == true else { return }
        loading = true
        libraryTask = Task {
            guard !Task.isCancelled else { return }
            do {
                switch shelf {
                case .playlists:
                    let more = try await playlistBatch?.nextBatch()
                    guard !Task.isCancelled, checkAccess() else { return }
                    playlistBatch = more
                    if let more { playlists += Array(more) }
                case .albums:
                    let more = try await albumBatch?.nextBatch()
                    guard !Task.isCancelled, checkAccess() else { return }
                    albumBatch = more
                    if let more { albums += Array(more) }
                }
            } catch {
                guard let problem = requestProblem(for: error) else { return }
                libraryProblem = problem
            }
            loading = false
        }
    }

    var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    func editQuery(_ text: String) {
        // SwiftUI can set the same text again, which must not drop the results.
        guard text != query else { return }
        searchTask?.cancel()
        searchTask = nil
        query = authorized ? text : ""
        catalog = .idle
    }

    /** Send only a submitted term to Apple. Editing, clearing or disconnecting invalidates even a late answer. */
    func search() {
        let term = self.term
        guard checkAccess(), !term.isEmpty else { return }
        searchTask?.cancel()
        catalog = .searching
        searchTask = Task {
            guard !Task.isCancelled else { return }
            do {
                let songs = try await requests.search(term)
                guard !Task.isCancelled, checkAccess() else { return }
                catalog = .results(songs)
            } catch {
                guard let problem = requestProblem(for: error) else { return }
                catalog = .failed(problem)
            }
        }
    }

    func playCatalogSong(id: String) {
        guard checkAccess(), canPlay == true, case let .results(songs) = catalog,
              let song = songs.first(where: { $0.id == id }), let enqueue = song.enqueue else { return }
        playback.start(song.title, requiresSubscription: true, setQueue: enqueue)
    }

    func play(_ playlist: MusicKit.Playlist, shuffle: Bool = false) {
        guard checkAccess() else { return }
        playback.start(playlist.name, shuffle: shuffle) {
            ApplicationMusicPlayer.shared.queue = ApplicationMusicPlayer.Queue(for: [playlist])
        }
    }

    func play(_ album: MusicKit.Album) {
        guard checkAccess() else { return }
        playback.start(album.title) { ApplicationMusicPlayer.shared.queue = ApplicationMusicPlayer.Queue(for: [album]) }
    }

    /** Called before the app's own player starts. */
    func pauseForOtherPlayback() {
        playback.yield()
    }

    /** Why a tap didn't play. Without a subscription, owned music can still play, so that only explains a failure. */
    static func playFailure(for error: Error?, canPlay: Bool) -> AppleMusicPlayback.Failure {
        let known = if let error { problem(for: error) } else { Problem.failed }
        let message = if known != .failed {
            known.message
        } else if !canPlay {
            Problem.noSubscription.message
        } else {
            "Apple Music didn’t start. Open the Music app, play something there, then try again."
        }
        let code = error.map { error in
            let detail = error as NSError
            return "\(detail.domain) \(detail.code)"
        }
        return AppleMusicPlayback.Failure(message: message, code: code)
    }

    /** Account access can end before the device's authorization status changes. */
    func requestProblem(for error: Error) -> Problem? {
        guard !Task.isCancelled, checkAccess() else { return nil }
        let problem = Self.problem(for: error)
        if problem == .denied || problem == .notSignedIn || problem == .privacy {
            tokenProblem = problem
            clearSession()
            return nil
        }
        return problem
    }

    private static func problem(for error: Error) -> Problem {
        guard let token = error as? MusicTokenRequestError else { return .failed }
        switch token {
        case .developerTokenRequestFailed: return .notSetUp
        case .userNotSignedIn: return .notSignedIn
        case .privacyAcknowledgementRequired: return .privacy
        case .permissionDenied, .userTokenRevoked: return .denied
        default: return .failed
        }
    }
}

extension AppleMusicModel.Problem {
    var message: String {
        switch self {
        case .denied: "Enzign Archive isn’t allowed to use Apple Music. Turn it on in Settings › Privacy & Security › Media & Apple Music."
        case .restricted: "Apple Music is restricted on this device, for example by Screen Time."
        case .noSubscription: "Playing catalog songs requires an Apple Music subscription. You can still play music you own."
        case .notSetUp: "Apple Music isn’t set up for this build of Enzign Archive yet."
        case .notSignedIn: "Sign in to Apple Music in the Music app or in Settings, then try again."
        case .privacy: "Open the Music app once and accept Apple’s privacy notice, then try again."
        case .failed: "Apple Music didn’t answer. Try again."
        }
    }
}
