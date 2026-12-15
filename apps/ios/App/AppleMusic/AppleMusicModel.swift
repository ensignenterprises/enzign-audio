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

    /** Pauses the app's own player; set by AppModel so only one player is audible. */
    @ObservationIgnored var pauseOtherPlayback: () -> Void = {}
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
            Task { @MainActor [weak self] in self?.playerChanged() }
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

    func play(_ playlist: MusicKit.Playlist) async {
        await play(ApplicationMusicPlayer.Queue(for: [playlist]))
    }

    func play(_ album: MusicKit.Album) async {
        await play(ApplicationMusicPlayer.Queue(for: [album]))
    }

    func togglePlay() async {
        let player = ApplicationMusicPlayer.shared
        if player.state.playbackStatus == .playing {
            player.pause()
        } else {
            pauseOtherPlayback()
            try? await player.play()
        }
    }

    /** Called before the app's own player starts. */
    func pauseForOtherPlayback() {
        let player = ApplicationMusicPlayer.shared
        if player.state.playbackStatus == .playing { player.pause() }
    }

    private func play(_ queue: ApplicationMusicPlayer.Queue) async {
        guard canPlay else {
            problem = .noSubscription
            return
        }
        let player = ApplicationMusicPlayer.shared
        pauseOtherPlayback()
        player.queue = queue
        do {
            try await player.play()
        } catch {
            problem = Self.problem(for: error)
        }
    }

    private func playerChanged() {
        if ApplicationMusicPlayer.shared.state.playbackStatus == .playing { pauseOtherPlayback() }
    }

    private static func problem(for error: Error) -> Problem {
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
