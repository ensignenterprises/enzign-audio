import Foundation
import MusicKit
import Observation

/** The part of MusicKit's player that starting and stopping needs, so tests can stand in for it. */
@MainActor
protocol AppleMusicPlayer: AnyObject {
    var isPlaying: Bool { get }
    func setShuffle(_ enabled: Bool)
    func play() async throws
    func pause()
    func stopAndClearQueue()
}

@MainActor
final class MusicKitPlayer: AppleMusicPlayer {
    var isPlaying: Bool { ApplicationMusicPlayer.shared.state.playbackStatus == .playing }
    func setShuffle(_ enabled: Bool) {
        ApplicationMusicPlayer.shared.state.shuffleMode = enabled ? .songs : .off
    }

    func play() async throws { try await ApplicationMusicPlayer.shared.play() }
    func pause() { ApplicationMusicPlayer.shared.pause() }
    func stopAndClearQueue() {
        ApplicationMusicPlayer.shared.stop()
        ApplicationMusicPlayer.shared.queue = []
    }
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
    private(set) var requiresSubscription = false
    /** Grows with every start, so a late answer to an older tap is ignored. */
    private(set) var attempt = 0

    /** Pauses every other player in the app. */
    @ObservationIgnored var pauseOthers: () -> Void = {}
    @ObservationIgnored private let player: AppleMusicPlayer
    @ObservationIgnored private let startLimit: Duration
    @ObservationIgnored private let explain: @MainActor (Error?) -> Failure
    @ObservationIgnored private var setQueue: @MainActor () -> Void = {}
    @ObservationIgnored private var timeout: Task<Void, Never>?
    @ObservationIgnored private var endYield: Task<Void, Never>?
    /** After disconnect even a delayed lock-screen event must wait for a fresh tap. */
    @ObservationIgnored private var cleared = false
    /** MusicKit answered the current start, so a playing state belongs to it. */
    @ObservationIgnored private var answered = false
    /** play() calls MusicKit hasn't answered. Any of them can still start making sound. */
    @ObservationIgnored private var starts: [Int: Task<Void, Never>] = [:]
    /** Another player took over before Apple Music started, so a late start must stay silent. */
    @ObservationIgnored private var yielded = false
    /** How far MusicKit's playing state can lag behind its answer. */
    @ObservationIgnored private let lag: Duration

    init(player: AppleMusicPlayer, startLimit: Duration = .seconds(15), lag: Duration = .seconds(2), explain: @escaping @MainActor (Error?) -> Failure) {
        self.player = player
        self.startLimit = startLimit
        self.lag = lag
        self.explain = explain
    }

    func start(_ title: String, shuffle: Bool = false, requiresSubscription: Bool = false, setQueue: @escaping @MainActor () -> Void) {
        cleared = false
        self.requiresSubscription = requiresSubscription
        self.title = title
        // MusicKit remembers shuffle across queues. Apply this tap's mode on every start and retry.
        self.setQueue = { [player] in
            setQueue()
            player.setShuffle(shuffle)
        }
        retry()
    }

    /** Starts the last tapped item from its beginning. */
    func retry() {
        guard !cleared else { return }
        // Whatever still plays would otherwise look like the new item starting.
        if player.isPlaying { player.pause() }
        begin(setQueue)
    }

    func togglePlay() {
        guard !cleared else { return }
        if player.isPlaying {
            player.pause()
        } else {
            begin {}
        }
    }

    /** Forget the old queue, including its retry closure. MusicKit may still answer a cancelled play. */
    func reset() {
        attempt += 1
        cleared = true
        yielded = false
        timeout?.cancel()
        endYield?.cancel()
        for task in starts.values { task.cancel() }
        starts.removeAll()
        title = ""
        requiresSubscription = false
        setQueue = {}
        state = .idle
        player.stopAndClearQueue()
    }

    /** Called before another player in the app starts. */
    func yield() {
        if state != .idle, state != .started || !starts.isEmpty {
            attempt += 1
            timeout?.cancel()
            yielded = true
            state = .idle
            player.pause()
            endYieldAfterLag()
        } else if player.isPlaying {
            player.pause()
        }
    }

    /** Lets the lock screen start Apple Music again once no earlier start can still turn audible. */
    private func endYieldAfterLag() {
        guard starts.isEmpty else { return }
        let current = attempt
        endYield?.cancel()
        endYield = Task { [weak self, lag] in
            try? await Task.sleep(for: lag)
            guard !Task.isCancelled, let self, attempt == current else { return }
            yielded = false
        }
    }

    /** MusicKit's state changed, from here, the lock screen or Control Center. */
    func playerChanged() {
        guard player.isPlaying else { return }
        if cleared || yielded {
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
        starts[current] = Task { [weak self, player] in
            guard !Task.isCancelled else { return }
            do {
                try await player.play()
                self?.finished(current, nil)
            } catch {
                self?.finished(current, error)
            }
        }
    }

    private func finished(_ current: Int, _ error: Error?) {
        starts[current] = nil
        guard current == attempt else {
            if cleared, player.isPlaying { player.stopAndClearQueue() }
            if yielded {
                if player.isPlaying { player.pause() }
                endYieldAfterLag()
            }
            return
        }
        answered = true
        if let error {
            timeout?.cancel()
            let failure = explain(error)
            // A revoked token can reset the entire session while handling this error.
            if current == attempt { state = .failed(failure) }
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
