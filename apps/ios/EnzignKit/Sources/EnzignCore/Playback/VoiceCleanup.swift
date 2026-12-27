import Foundation
import Observation

/** What cleaning needs from the player. */
@MainActor
public protocol StoryPlayer: AnyObject {
    /** The story and file being played, or nil for music and an empty player. */
    var story: (book: String, part: String)? { get }
    var positionMs: Int64 { get }
    var isPlaying: Bool { get }
    func togglePlay()
    /** Asks the system to keep the app running while a paused story is being cleaned. */
    func keepRunning(_ on: Bool)
    /** Opens the current file again at a position, after its story changed in [CleanVoices]. */
    func reload(at positionMs: Int64)
}

/** The server answered that it can't clean this recording. */
public struct VoiceRefused: Error {
    public init() {}
}

/** The server calls that cleaning needs. */
public struct VoiceServer: Sendable {
    let cleansVoices: @Sendable () async throws -> Bool
    /** Whether cleaned audio is ready at a position in a file. Throws [VoiceRefused] if it never will be. */
    let prepare: @Sendable (_ part: String, _ positionMs: Int64) async throws -> Bool

    public init(
        cleansVoices: @escaping @Sendable () async throws -> Bool,
        prepare: @escaping @Sendable (_ part: String, _ positionMs: Int64) async throws -> Bool
    ) {
        self.cleansVoices = cleansVoices
        self.prepare = prepare
    }
}

/**
 * Switches a story between its original and cleaned recording. The story
 * pauses until the server has cleaned enough to go on from the same place.
 * Pressing play meanwhile keeps the original going until then.
 */
@MainActor
@Observable
public final class VoiceCleanup {
    /** The server can clean voices. */
    public private(set) var available = false
    /** The story being prepared. */
    public private(set) var preparing: String?
    /** The story that could not be cleaned. */
    public private(set) var failed: String?

    private var changes = 0
    @ObservationIgnored private let voices: CleanVoices
    @ObservationIgnored private let server: VoiceServer
    @ObservationIgnored private let retryDelay: Duration
    @ObservationIgnored private weak var player: StoryPlayer?
    @ObservationIgnored private var task: Task<Void, Never>?
    /** The story was playing, and only cleaning paused it. */
    @ObservationIgnored private var resume = false

    private static let rewindMs: Int64 = 3000
    /** The server promises five seconds from the position it was asked about. */
    private static let readyMs: Int64 = 4000
    private static let maxMisses = 3

    public init(player: StoryPlayer, voices: CleanVoices, server: VoiceServer, retryDelay: Duration = .milliseconds(1500)) {
        self.player = player
        self.voices = voices
        self.server = server
        self.retryDelay = retryDelay
    }

    /** Asks until the server has answered once. */
    public func checkAvailability() async {
        guard !available, let answer = try? await server.cleansVoices() else { return }
        available = answer
    }

    public func isOn(_ book: String) -> Bool {
        _ = changes
        return voices.contains(book)
    }

    /** Turning off a saved choice never needs an answer from the server. */
    public func canToggle(_ book: String) -> Bool { available || isOn(book) }

    public func turnOn() {
        guard let player, let book = player.story?.book, preparing != book else { return }
        task?.cancel()
        failed = nil
        preparing = book
        resume = player.isPlaying
        if resume { player.togglePlay() }
        player.keepRunning(true)
        task = Task { [weak self] in
            await self?.prepare(book)
            if !Task.isCancelled { self?.finish() }
        }
    }

    /** Once a listener has pressed play anywhere, pausing again is up to them. */
    public func playbackStarted() { resume = false }

    /** Plays the original until the cleaned recording is ready. */
    public func keepListening() {
        if let player, !player.isPlaying { player.togglePlay() }
    }

    /** Plays the original again, or stops waiting for the cleaned recording. */
    public func turnOff() {
        failed = nil
        let book = player?.story?.book
        if preparing != nil, book == nil || preparing == book {
            cancel()
            if resume, let player, book != nil, !player.isPlaying { player.togglePlay() }
        } else if let player, let book, voices.contains(book) {
            choose(book, clean: false)
            player.reload(at: player.positionMs)
        }
    }

    public func cancel() {
        task?.cancel()
        failed = nil
        finish()
    }

    private func finish() {
        task = nil
        preparing = nil
        player?.keepRunning(false)
    }

    private func prepare(_ book: String) async {
        var misses = 0
        while misses < Self.maxMisses {
            guard let story = player?.story, story.book == book, let from = startingPoint else { return }
            let ready: Bool
            do {
                ready = try await server.prepare(story.part, from)
                misses = 0
            } catch is VoiceRefused {
                break
            } catch {
                misses += 1
                try? await Task.sleep(for: retryDelay)
                if Task.isCancelled { return }
                continue
            }
            guard !Task.isCancelled, let at = startingPoint else { return }
            if ready, let player, let now = player.story, now == story, abs(at - from) < Self.readyMs {
                let start = resume && !player.isPlaying
                choose(book, clean: true)
                player.reload(at: at)
                if start { player.togglePlay() }
                return
            }
        }
        guard let player, player.story?.book == book else { return }
        failed = book
        if resume, !player.isPlaying { player.togglePlay() }
    }

    /** After the pause, repeat the last words. Someone who kept listening doesn't need them. */
    private var startingPoint: Int64? {
        guard let player else { return nil }
        return resume && !player.isPlaying ? max(0, player.positionMs - Self.rewindMs) : player.positionMs
    }

    private func choose(_ book: String, clean: Bool) {
        voices.set(book, clean: clean)
        changes += 1
    }
}
