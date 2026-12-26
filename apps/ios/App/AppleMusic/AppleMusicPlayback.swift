import Foundation
import MusicKit
import Observation

/** The part of MusicKit's player that starting and stopping needs, so tests can stand in for it. */
@MainActor
protocol AppleMusicPlayer: AnyObject {
    var isPlaying: Bool { get }
    func play() async throws
    func pause()
}

@MainActor
final class MusicKitPlayer: AppleMusicPlayer {
    var isPlaying: Bool { ApplicationMusicPlayer.shared.state.playbackStatus == .playing }
    func play() async throws { try await ApplicationMusicPlayer.shared.play() }
    func pause() { ApplicationMusicPlayer.shared.pause() }
}

/**
 * Follows each tap until Apple Music plays or the user is told why it didn't. MusicKit can
 * throw, return without playing or never answer, so a start that isn't audible within
 * `startLimit` counts as failed.
 */
@MainActor
@Observable
final class AppleMusicPlayback {
    struct Failure: Equatable {
        let message: String
        /** Apple's error domain and number, for a bug report. Never a title. */
        let code: String?
    }

    enum State: Equatable {
        case idle
        case starting
        case started
        case failed(Failure)
    }

    private(set) var state: State = .idle
    /** What the user tapped last. */
    private(set) var title = ""
    /** Grows with every start, so a late answer to an older tap is ignored. */
    private(set) var attempt = 0

    /** Pauses every other player in the app. */
    @ObservationIgnored var pauseOthers: () -> Void = {}
    @ObservationIgnored private let player: AppleMusicPlayer
    @ObservationIgnored private let startLimit: Duration
    @ObservationIgnored private let explain: @MainActor (Error?) -> Failure
    @ObservationIgnored private var setQueue: @MainActor () -> Void = {}
    @ObservationIgnored private var timeout: Task<Void, Never>?
    /** MusicKit answered the current start, so a playing state belongs to it. */
    @ObservationIgnored private var answered = false
    /** Another player took over before Apple Music started, so a late start must stay silent. */
    @ObservationIgnored private var yielded = false

    init(player: AppleMusicPlayer, startLimit: Duration = .seconds(15), explain: @escaping @MainActor (Error?) -> Failure) {
        self.player = player
        self.startLimit = startLimit
        self.explain = explain
    }

    func start(_ title: String, setQueue: @escaping @MainActor () -> Void) {
        self.title = title
        self.setQueue = setQueue
        retry()
    }

    /** Starts the last tapped item from its beginning. */
    func retry() {
        // Whatever still plays would otherwise look like the new item starting.
        if player.isPlaying { player.pause() }
        begin(setQueue)
    }

    func togglePlay() {
        if player.isPlaying {
            player.pause()
        } else {
            begin {}
        }
    }

    /** Called before another player in the app starts. */
    func yield() {
        if state == .starting {
            attempt += 1
            timeout?.cancel()
            yielded = true
            state = .idle
            player.pause()
        } else if player.isPlaying {
            player.pause()
        }
    }

    /** MusicKit's state changed, from here, the lock screen or Control Center. */
    func playerChanged() {
        guard player.isPlaying else { return }
        if yielded {
            player.pause()
            return
        }
        pauseOthers()
        if state != .starting || answered { started() }
    }

    private func begin(_ prepare: @MainActor () -> Void) {
        attempt += 1
        let current = attempt
        answered = false
        yielded = false
        state = .starting
        pauseOthers()
        prepare()
        timeout?.cancel()
        timeout = Task { [weak self, startLimit] in
            try? await Task.sleep(for: startLimit)
            guard !Task.isCancelled else { return }
            self?.timedOut(current)
        }
        Task {
            do {
                try await player.play()
                finished(current, nil)
            } catch {
                finished(current, error)
            }
        }
    }

    private func finished(_ current: Int, _ error: Error?) {
        guard current == attempt else {
            if yielded {
                if player.isPlaying { player.pause() }
                yielded = false
            }
            return
        }
        answered = true
        if let error {
            timeout?.cancel()
            state = .failed(explain(error))
        } else if player.isPlaying {
            started()
        }
        // Otherwise the state can lag behind the answer: playerChanged or the timeout settles it.
    }

    private func timedOut(_ current: Int) {
        guard current == attempt, state == .starting else { return }
        if player.isPlaying {
            started()
        } else {
            answered = true
            state = .failed(explain(nil))
        }
    }

    private func started() {
        timeout?.cancel()
        state = .started
    }
}
