@testable import EnzignArchive
import XCTest

@MainActor
final class FakeAppleMusicPlayer: AppleMusicPlayer {
    var isPlaying = false
    var plays = 0
    var pauses = 0
    var stops = 0
    var shuffleModes: [Bool] = []

    func setShuffle(_ enabled: Bool) { shuffleModes.append(enabled) }

    /** What each play() does, first call first. */
    var answers: [@MainActor () async throws -> Void] = []

    func play() async throws {
        plays += 1
        if !answers.isEmpty { try await answers.removeFirst()() }
    }

    func pause() {
        pauses += 1
        isPlaying = false
    }

    func stopAndClearQueue() {
        stops += 1
        isPlaying = false
    }
}

@MainActor
final class AppleMusicPlaybackTests: XCTestCase {
    private typealias FakePlayer = FakeAppleMusicPlayer
    private let refusal = NSError(domain: "MPMusicPlayerControllerErrorDomain", code: 6)

    private func playback(_ player: FakePlayer, limit: Duration = .seconds(30), lag: Duration = .seconds(30), canPlay: Bool = true) -> AppleMusicPlayback {
        AppleMusicPlayback(player: player, startLimit: limit, lag: lag) { AppleMusicModel.playFailure(for: $0, canPlay: canPlay) }
    }

    private func eventually(_ what: String, until done: () -> Bool) async throws {
        for _ in 0 ..< 500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(done(), what)
    }

    private func failure(_ playback: AppleMusicPlayback) -> AppleMusicPlayback.Failure? {
        if case let .failed(failure) = playback.state { failure } else { nil }
    }

    func testATapShowsAtOnceAndThenPlays() async throws {
        let player = FakePlayer()
        player.answers = [{ player.isPlaying = true }]
        let playback = playback(player)
        var queued = 0
        playback.start("Album") { queued += 1 }
        XCTAssertEqual(playback.state, .starting)
        XCTAssertEqual(playback.title, "Album")
        try await eventually("started") { playback.state == .started }
        XCTAssertEqual(queued, 1)
    }

    func testPlaylistShuffleSurvivesRetryAndResumeUntilAnotherPlayTap() async throws {
        let player = FakePlayer()
        player.answers = [{ [refusal] in throw refusal }, { player.isPlaying = true }, { player.isPlaying = true }]
        let playback = playback(player)
        playback.start("Road trip", shuffle: true) {}
        try await eventually("failed") { self.failure(playback) != nil }
        playback.retry()
        try await eventually("retried") { playback.state == .started }
        playback.togglePlay()
        playback.togglePlay()
        try await eventually("resumed") { playback.state == .started }
        XCTAssertEqual(player.shuffleModes, [true, true])
        playback.start("Album") {}
        XCTAssertEqual(player.shuffleModes, [true, true, false])
    }

    func testARefusalShowsApplesCodeAndRetryPlaysTheItemAgain() async throws {
        let player = FakePlayer()
        player.answers = [{ [refusal] in throw refusal }, { player.isPlaying = true }]
        let playback = playback(player)
        var queued = 0
        playback.start("Album") { queued += 1 }
        try await eventually("failed") { self.failure(playback) != nil }
        XCTAssertEqual(failure(playback)?.code, "MPMusicPlayerControllerErrorDomain 6")
        playback.retry()
        XCTAssertEqual(playback.state, .starting)
        try await eventually("started") { playback.state == .started }
        XCTAssertEqual(queued, 2)
    }

    func testAnAnswerWithoutSoundFails() async throws {
        let player = FakePlayer()
        let playback = playback(player, limit: .milliseconds(50))
        playback.start("Album") {}
        try await eventually("failed") { self.failure(playback) != nil }
        XCTAssertNil(failure(playback)?.code)
    }

    func testNoAnswerFailsAndALateStartClearsTheMessage() async throws {
        let player = FakePlayer()
        player.answers = [{ try await Task.sleep(for: .seconds(60)) }]
        let playback = playback(player, limit: .milliseconds(50))
        playback.start("Album") {}
        try await eventually("failed") { self.failure(playback) != nil }
        player.isPlaying = true
        playback.playerChanged()
        XCTAssertEqual(playback.state, .started)
    }

    func testALateRefusalOfAnOlderTapIsIgnored() async throws {
        let player = FakePlayer()
        var refused = false
        player.answers = [
            { [refusal] in
                try await Task.sleep(for: .milliseconds(100))
                refused = true
                throw refusal
            },
            { player.isPlaying = true },
        ]
        let playback = playback(player)
        playback.start("First") {}
        try await eventually("first asked") { player.plays == 1 }
        playback.start("Second") {}
        try await eventually("first refused") { refused }
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(playback.state, .started)
        XCTAssertEqual(playback.title, "Second")
    }

    func testAStartOvertakenByAnotherPlayerStaysSilent() async throws {
        let player = FakePlayer()
        player.answers = [{
            try await Task.sleep(for: .milliseconds(50))
            player.isPlaying = true
        }]
        let playback = playback(player)
        playback.start("Album") {}
        try await eventually("asked") { player.plays == 1 }
        playback.yield()
        let before = player.pauses
        try await eventually("paused again") { player.pauses > before }
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(playback.state, .idle)
    }

    func testAStateThatLagsBehindTheAnswerStaysSilentToo() async throws {
        let player = FakePlayer()
        var answers = 0
        player.answers = [
            { try await Task.sleep(for: .milliseconds(20)); answers += 1 },
            { try await Task.sleep(for: .milliseconds(60)); answers += 1 },
        ]
        let playback = playback(player)
        playback.start("First") {}
        playback.start("Second") {}
        try await eventually("asked") { player.plays == 2 }
        playback.yield()
        var takeovers = 0
        playback.pauseOthers = { takeovers += 1 }
        for answered in 1 ... 2 {
            try await eventually("answered") { answers == answered }
            try await Task.sleep(for: .milliseconds(10))
            player.isPlaying = true
            playback.playerChanged()
            XCTAssertFalse(player.isPlaying)
        }
        XCTAssertEqual(takeovers, 0)
    }

    func testATimedOutStartCannotTakeOverLater() async throws {
        let player = FakePlayer()
        player.answers = [{ try await Task.sleep(for: .seconds(60)) }]
        let playback = playback(player, limit: .milliseconds(50))
        playback.start("Album") {}
        try await eventually("failed") { self.failure(playback) != nil }
        playback.yield()
        player.isPlaying = true
        playback.playerChanged()
        XCTAssertFalse(player.isPlaying)
    }

    func testTheLockScreenCanStartAppleMusicAgainAfterAYield() async throws {
        let player = FakePlayer()
        let playback = playback(player, lag: .milliseconds(20))
        playback.start("Album") {}
        try await eventually("asked") { player.plays == 1 }
        playback.yield()
        try await Task.sleep(for: .milliseconds(300))
        player.isPlaying = true
        playback.playerChanged()
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(playback.state, .started)
    }

    func testAFailedResumeIsShown() async throws {
        let player = FakePlayer()
        player.answers = [{ [refusal] in throw refusal }]
        let playback = playback(player)
        playback.togglePlay()
        try await eventually("failed") { self.failure(playback) != nil }
    }

    func testNoSubscriptionOnlyExplainsAFailure() async throws {
        let player = FakePlayer()
        player.answers = [{ [refusal] in throw refusal }]
        let playback = playback(player, canPlay: false)
        playback.start("Album") {}
        try await eventually("failed") { self.failure(playback) != nil }
        XCTAssertEqual(player.plays, 1)
        XCTAssertEqual(failure(playback)?.message, AppleMusicModel.Problem.noSubscription.message)
    }

    func testResetCancelsAnUnstartedPlayAndForgetsItsRetry() async throws {
        let player = FakePlayer()
        let playback = playback(player)
        var queued = 0
        playback.start("Old", requiresSubscription: true) { queued += 1 }
        playback.reset()
        playback.retry()
        playback.togglePlay()
        await Task.yield()
        XCTAssertEqual(player.plays, 0)
        XCTAssertEqual(player.stops, 1)
        XCTAssertEqual(queued, 1)
        XCTAssertEqual(playback.title, "")
        XCTAssertFalse(playback.requiresSubscription)
        XCTAssertEqual(playback.state, .idle)
    }

    func testDisconnectedPlaybackCannotReclaimTheSpeakerUntilANewTap() async throws {
        let player = FakePlayer()
        let playback = playback(player)
        var release: CheckedContinuation<Void, Never>?
        var cancelled = false
        player.answers = [{
            await withCheckedContinuation { release = $0 }
            cancelled = Task.isCancelled
            player.isPlaying = true
        }, { player.isPlaying = true }]
        var takeovers = 0
        playback.pauseOthers = { takeovers += 1 }
        playback.start("Old") {}
        try await eventually("asked") { release != nil }
        playback.reset()
        release?.resume()
        try await eventually("stopped again") { player.stops == 2 }
        XCTAssertTrue(cancelled)
        player.isPlaying = true
        playback.playerChanged()
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(playback.state, .idle)
        XCTAssertEqual(takeovers, 1)
        playback.start("New") {}
        try await eventually("new start") { playback.state == .started }
        XCTAssertEqual(takeovers, 2)
    }
}
