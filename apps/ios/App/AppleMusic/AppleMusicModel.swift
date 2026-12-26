import Combine
import Foundation
import MusicKit
import Observation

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

    private(set) var status: MusicAuthorization.Status = MusicAuthorization.currentStatus
    private(set) var canPlay = true
    private(set) var problem: Problem?
    private(set) var loading = false
    private(set) var playlists: [MusicKit.Playlist] = []
    private(set) var albums: [MusicKit.Album] = []
    /** The latest batch of each, which knows whether there's another. */
    private(set) var playlistBatch: MusicItemCollection<MusicKit.Playlist>?
    private(set) var albumBatch: MusicItemCollection<MusicKit.Album>?

    /** Follows a tap until it plays or fails. Its problems show beside the player, not in the list. */
    @ObservationIgnored private(set) lazy var playback = AppleMusicPlayback(player: MusicKitPlayer()) { [weak self] error in
        AppleMusicModel.playFailure(for: error, canPlay: self?.canPlay ?? true)
    }

    /** Pauses the app's own player; set by AppModel so only one player is audible. */
    var pauseOtherPlayback: () -> Void {
        get { playback.pauseOthers }
        set { playback.pauseOthers = newValue }
    }

    @ObservationIgnored private var watcher: AnyCancellable?
    @ObservationIgnored private var loaded = false

    /** The model when this build has Apple Music turned on, or nil to hide it. */
    static func fromBundle(_ bundle: Bundle = .main) -> AppleMusicModel? {
        (bundle.object(forInfoDictionaryKey: "EnzignAppleMusicEnabled") as? String)?.uppercased() == "YES" ? AppleMusicModel() : nil
    }

    init() {
        // Apple Music can also start from the lock screen or Control Center.
        watcher = ApplicationMusicPlayer.shared.state.objectWillChange.sink { [weak self] _ in
            // objectWillChange fires before the change lands, so check on the next turn.
            Task { @MainActor [weak self] in self?.playback.playerChanged() }
        }
    }

    var authorized: Bool { status == .authorized }

    func requestAccess() async {
        status = await MusicAuthorization.request()
        switch status {
        case .authorized: problem = nil
        case .restricted: problem = .restricted
        default: problem = .denied
        }
        if authorized { await load() }
    }

    /** Reads the first page of the user's playlists and albums, and whether they can play. */
    func load(force: Bool = false) async {
        status = MusicAuthorization.currentStatus
        guard authorized, !loading, force || !loaded else { return }
        loading = true
        defer { loading = false }
        do {
            canPlay = try await MusicSubscription.current.canPlayCatalogContent
            var playlistRequest = MusicLibraryRequest<MusicKit.Playlist>()
            playlistRequest.limit = 50
            playlistBatch = try await playlistRequest.response().items
            playlists = Array(playlistBatch ?? [])
            var albumRequest = MusicLibraryRequest<MusicKit.Album>()
            albumRequest.limit = 50
            albumBatch = try await albumRequest.response().items
            albums = Array(albumBatch ?? [])
            loaded = true
            problem = canPlay ? nil : .noSubscription
        } catch {
            problem = Self.problem(for: error)
        }
    }

    func loadMore(_ shelf: Shelf) async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        do {
            switch shelf {
            case .playlists:
                if let batch = playlistBatch, batch.hasNextBatch, let more = try await batch.nextBatch() {
                    playlistBatch = more
                    playlists += Array(more)
                }
            case .albums:
                if let batch = albumBatch, batch.hasNextBatch, let more = try await batch.nextBatch() {
                    albumBatch = more
                    albums += Array(more)
                }
            }
        } catch {
            problem = Self.problem(for: error)
        }
    }

    func play(_ playlist: MusicKit.Playlist, shuffle: Bool = false) {
        playback.start(playlist.name, shuffle: shuffle) {
            ApplicationMusicPlayer.shared.queue = ApplicationMusicPlayer.Queue(for: [playlist])
        }
    }

    func play(_ album: MusicKit.Album) {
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

    static func problem(for error: Error) -> Problem {
        guard let token = error as? MusicTokenRequestError else { return .failed }
        switch token {
        case .developerTokenRequestFailed: return .notSetUp
        case .userNotSignedIn: return .notSignedIn
        case .privacyAcknowledgementRequired: return .privacy
        case .permissionDenied: return .denied
        default: return .failed
        }
    }
}

extension AppleMusicModel.Problem {
    var message: String {
        switch self {
        case .denied: "Enzign Archive isn’t allowed to use Apple Music. Turn it on in Settings › Enzign Archive › Media & Apple Music."
        case .restricted: "Apple Music is restricted on this device, for example by Screen Time."
        case .noSubscription: "Playing needs an Apple Music subscription. Your library still shows here."
        case .notSetUp: "Apple Music isn’t set up for this build of Enzign Archive yet."
        case .notSignedIn: "Sign in to Apple Music in the Music app or in Settings, then try again."
        case .privacy: "Open the Music app once and accept Apple’s privacy notice, then try again."
        case .failed: "Apple Music didn’t answer. Try again."
        }
    }
}
