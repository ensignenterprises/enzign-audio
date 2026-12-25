import EnzignAPI
import EnzignCore
import Foundation
import Observation
import UIKit

typealias LibraryAlbumDetail = Components.Schemas.LibraryAlbumDetail
typealias LibraryBookDetail = Components.Schemas.LibraryBookDetail

/** Coordinates the queue, player, position saving and system controls. */
@MainActor
@Observable
final class PlaybackModel: StoryPlayer {
    private(set) var queue: PlaybackQueue?
    private(set) var repeatMode: QueueRepeat = .off
    let sleep = PlayerSleep()
    private(set) var voice: VoiceCleanup?
    private(set) var isPlaying = false
    private(set) var buffering = false
    private(set) var failed = false
    private(set) var positionMs: Int64 = 0
    private(set) var durationMs: Int64 = 0
    private(set) var rate: Float = 1
    private(set) var otherQueueKind: PlaybackKind?
    var showPlayer = false
    @ObservationIgnored var willPlay: () -> Void = {}
    /** Called once for each item as it becomes audible, and again when it goes on after a pause. */
    @ObservationIgnored var heard: (ShelfEntry) -> Void = { _ in }
    @ObservationIgnored private var heardItem = false

    private let engine = PlaybackEngine()
    private let progress = PlaybackProgress()
    private let persistence = PlaybackPersistence()
    private let controls = NowPlayingControls()
    private let audio = AudioSessionEvents()
    private let background = BackgroundTime("Clean up voice")
    @ObservationIgnored private var connection: DeviceConnection?
    @ObservationIgnored private var history = LocalPlaybackHistory()
    @ObservationIgnored private var backgroundObserver: NSObjectProtocol?
    @ObservationIgnored private var lastPlayedAt: Date?
    private var finished = false
    @ObservationIgnored private let copies = SmallerCopies()
    private var upcomingDurationMs: Double = 0

    init() {
        engine.onEvent = { [weak self] event in self?.handle(event) }
        controls.attach(self)
        audio.start(self)
        backgroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if self.isPlaying { self.savePosition(force: true) }
                self.checkpoint(force: true)
            }
        }
    }

    deinit {
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) }
    }

    func attachNarrator(_ narrator: ReaderNarrator) {
        controls.narrator = narrator
        audio.narrator = narrator
        narrator.activateAudio = { [weak self] in self?.audio.activate(spoken: true) }
        narrator.updateControls = { [weak self] in
            if let self { controls.update(self) }
        }
    }

    /** Restores this pairing's last queue paused, with no media request until play. */
    func attach(
        _ connection: DeviceConnection?, positions: PositionLog?, cleanVoices: CleanVoices?,
        artwork: LibraryArtwork<UIImage>? = nil
    ) {
        guard connection !== self.connection else { return }
        stop()
        showPlayer = false
        engine.loader?.close()
        engine.loader = connection.map { MediaLoader(routes: $0.routes, savedAudio: $0.savedAudio) }
        engine.downloads = connection?.downloads
        engine.cleanVoices = cleanVoices
        controls.library = artwork
        voice?.cancel()
        voice = connection.flatMap { connection in
            cleanVoices.map { VoiceCleanup(player: self, voices: $0, server: VoiceServer(client: connection.client)) }
        }
        self.connection = connection
        progress.attach(connection, positions: positions)
        history = persistence.attach(pairingKey: connection?.storageKey)
        otherQueueKind = nil
        if let entry = history.current { select(entry, autoplay: false, persist: false) }
    }

    var story: (book: String, part: String)? { queue.flatMap { queue in queue.item.bookId.map { ($0, queue.item.id) } } }

    func keepRunning(_ on: Bool) { background.keep(on) }

    func reload(at positionMs: Int64) {
        guard let queue else { return }
        self.positionMs = clampedPosition(positionMs)
        // The successor may be from the same story.
        engine.prepareNext(nil)
        engine.select(queue.item, at: self.positionMs)
        updateNext()
        if isPlaying { engine.play(at: rate) }
        controls.update(self)
        checkpoint(force: true)
    }

    var isBook: Bool { queue?.isBook ?? false }
    var cues: [PlaybackCue] { queue?.cues ?? [] }
    var currentCue: Int? { queue?.currentCue(in: cues, positionMs: positionMs) }
    var remainingTimeMs: Int64 {
        let remaining = (Double(max(0, durationMs - positionMs)) + upcomingDurationMs) / Double(rate)
        return Int64(exactly: remaining.rounded(.towardZero)) ?? 0
    }

    func savedPosition(book: String) -> BookPosition? { progress.position(book: book) }
    func savedPositions(books: [String]) -> [String: BookPosition] { progress.positions(books: books) }
    func flushPositions() { progress.flush() }

    func playAlbum(_ detail: LibraryAlbumDetail, at index: Int) {
        guard detail.tracks.indices.contains(index) else { return }
        let items = detail.tracks.map { QueueItem(track: $0, artist: detail.album.artist, collection: detail.album.title, albumId: detail.album.id) }
        start(PlaybackQueue(items: items, start: index))
    }

    func playBook(_ detail: LibraryBookDetail, at index: Int, positionMs: Int64 = 0) {
        guard detail.parts.indices.contains(index) else { return }
        let items = detail.parts.map {
            QueueItem(track: $0, artist: detail.book.author ?? detail.book.artist, collection: detail.book.title, bookId: detail.book.id)
        }
        let speed = savedPosition(book: detail.book.id).map { Float($0.rate) } ?? 1
        start(PlaybackQueue(items: items, start: index), at: positionMs, rate: speed)
    }

    /** Goes on with the current song as the story it has become. Resuming the music won't return to it. */
    func continueAsStory(_ detail: LibraryBookDetail, at index: Int) {
        let wasPlaying = isPlaying
        playBook(detail, at: index, positionMs: positionMs)
        history.removeMusic(detail.parts[index].id)
        if history[.music] == nil { otherQueueKind = nil }
        checkpoint(force: true, queueChanged: true)
        if !wasPlaying { pause() }
    }

    func playTracks(_ tracks: [LibraryTrack], at index: Int, shuffle: Bool = false) {
        guard tracks.indices.contains(index) else { return }
        let items = tracks.map { QueueItem(track: $0, artist: nil, collection: nil) }
        start(PlaybackQueue(items: items, start: index, shuffle: shuffle))
    }

    func playSpokenFolder(_ tracks: [LibraryTrack], at index: Int) {
        guard tracks.indices.contains(index) else { return }
        let items = tracks.map { QueueItem(track: $0, artist: nil, collection: nil, bookId: $0.bookId) }
        start(PlaybackQueue(items: items, start: index), rate: isBook ? rate : 1)
    }

    func playStoryFolder(_ stories: [LibraryBookDetail], at selected: Int, positions: [String: BookPosition]) {
        guard stories.indices.contains(selected), !stories[selected].parts.isEmpty else { return }
        let entry = PlaybackQueue.storyFolder(stories, start: selected, positions: positions)
        start(entry.queue, at: entry.positionMs, rate: entry.rate ?? (isBook ? rate : 1))
    }

    func switchQueue() {
        guard let otherQueueKind, let entry = history[otherQueueKind] else { return }
        pause()
        select(entry, autoplay: true)
    }

    func togglePlay() { isPlaying ? pause() : resume() }

    func resume() {
        guard let queue, !isPlaying, audio.canStartPlayback() else { return }
        let now = Date()
        let kind: PlaybackKind = queue.isBook ? .spoken : .music
        let target = cursor.resumePosition(for: kind, now: now)
        if target != positionMs || finished {
            positionMs = target
            engine.seek(to: target)
        }
        finished = false
        self.queue?.beginPlayback()
        lastPlayedAt = now
        isPlaying = true
        buffering = true
        failed = false
        voice?.playbackStarted()
        willPlay()
        audio.activate(spoken: isBook)
        if isPlaying { engine.play(at: rate) }
        checkpoint(force: true, queueChanged: queue.progressBookId != self.queue?.progressBookId)
        controls.update(self)
    }

    func pause() {
        audio.cancelResume()
        pauseForInterruption()
    }

    func pauseForInterruption() {
        let wasPlaying = isPlaying
        isPlaying = false
        heardItem = false
        buffering = false
        engine.pause()
        if wasPlaying {
            savePosition(force: true)
            checkpoint(force: true)
        }
        controls.update(self)
    }

    func stop() {
        pause()
        sleep.cancel()
        engine.select(nil, at: 0)
        queue = nil
        repeatMode = .off
        failed = false
        finished = false
        lastPlayedAt = nil
        positionMs = 0
        durationMs = 0
        upcomingDurationMs = 0
        controls.update(self)
    }

    func next() {
        guard var queue, queue.advance(repeating: repeatMode, automatic: false) else { return }
        savePosition(force: true)
        move(to: queue)
    }

    func previous() {
        guard var queue else { return }
        if positionMs > 3000 || !queue.back() {
            seek(to: 0)
            return
        }
        savePosition(force: true)
        move(to: queue)
    }

    func seek(to milliseconds: Int64) {
        guard queue != nil else { return }
        finished = false
        positionMs = clampedPosition(milliseconds)
        lastPlayedAt = Date()
        engine.seek(to: positionMs)
        controls.update(self)
        savePosition(force: true)
        checkpoint(force: true)
    }

    func skip(seconds: Int64) { seek(to: positionMs + seconds * 1000) }

    func setRate(_ newRate: Float) {
        guard (0.25...4).contains(newRate) else { return }
        rate = newRate
        if isPlaying { engine.play(at: newRate) }
        controls.update(self)
        savePosition(force: true)
        checkpoint(force: true)
    }

    func setRepeat(_ mode: QueueRepeat) {
        repeatMode = mode
        updateNext()
        controls.update(self)
        checkpoint(force: true)
    }

    func jump(to cue: PlaybackCue) {
        guard var queue, queue.items.indices.contains(cue.itemIndex) else { return }
        if cue.itemIndex == queue.current {
            seek(to: cue.positionMs)
            resume()
            return
        }
        savePosition(force: true)
        queue.jump(to: cue.itemIndex)
        select(LocalPlaybackQueue(queue: queue, cursor: newCursor(at: cue.positionMs)), autoplay: true)
    }

    func setShuffle(_ on: Bool) { editQueue { $0.setShuffle(on) } }
    func moveTrack(from: Int, to: Int) { editQueue { $0.move(from: from, to: to) } }
    func removeTrack(at index: Int) { editQueue { $0.remove(at: index) } }

    func enqueue(_ track: LibraryTrack, next: Bool) {
        if queue == nil { playTracks([track], at: 0) }
        else { editQueue { $0.enqueue(track, next: next) } }
    }

    func snapshot(for source: DeviceConnection) -> Components.Schemas.QueueSnapshot? {
        guard source === connection else { return nil }
        return queue?.snapshot(at: positionMs, rate: rate, repeating: repeatMode)
    }

    func bookmarkTarget(for source: DeviceConnection) -> (bookId: String, trackId: String, positionMs: Int64)? {
        guard source === connection, let item = queue?.item, let book = item.bookId else { return nil }
        return (book, item.id, positionMs)
    }

    func restore(_ saved: Components.Schemas.PlaybackQueue, from source: DeviceConnection) -> Bool {
        guard source === connection, let restored = PlaybackQueue(saved: saved) else { return false }
        start(restored, at: saved.snapshot.positionMs, rate: saved.snapshot.playbackRate, repeating: saved.snapshot.repeatMode)
        return true
    }

    private var cursor: LocalPlaybackCursor {
        LocalPlaybackCursor(positionMs: positionMs, rate: rate, repeating: repeatMode, lastPlayedAt: lastPlayedAt, finished: finished)
    }

    private func newCursor(at positionMs: Int64) -> LocalPlaybackCursor {
        LocalPlaybackCursor(positionMs: positionMs, rate: rate, repeating: repeatMode, lastPlayedAt: nil)
    }

    private func start(_ queue: PlaybackQueue, at position: Int64 = 0, rate: Float = 1, repeating: QueueRepeat = .off) {
        guard connection != nil else { return }
        pause()
        let speed = (0.25...4).contains(rate) ? rate : 1
        let cursor = LocalPlaybackCursor(positionMs: position, rate: speed, repeating: repeating, lastPlayedAt: nil)
        select(LocalPlaybackQueue(queue: queue, cursor: cursor), autoplay: true)
    }

    private func move(to destination: PlaybackQueue, autoplay: Bool = true) {
        var destination = destination
        let position = destination.resumeStory(enteringFrom: queue?.item.bookId)
        select(LocalPlaybackQueue(queue: destination, cursor: newCursor(at: position)), autoplay: autoplay)
    }

    private func select(_ entry: LocalPlaybackQueue, autoplay: Bool, persist: Bool = true) {
        if sleep.atEnd { sleep.cancel() }
        audio.cancelResume()
        isPlaying = false
        heardItem = false
        buffering = false
        failed = false
        queue = entry.queue
        durationMs = max(0, entry.queue.item.durationMs)
        positionMs = clampedPosition(entry.cursor.positionMs)
        rate = entry.cursor.rate
        repeatMode = entry.cursor.repeating
        lastPlayedAt = entry.cursor.lastPlayedAt
        finished = entry.cursor.finished
        engine.select(entry.queue.item, at: positionMs)
        otherQueueKind = history[entry.kind.other] == nil ? nil : entry.kind.other
        updateNext()
        if persist { checkpoint(force: true, queueChanged: true) }
        controls.update(self)
        if autoplay { resume() }
    }

    private func editQueue(_ edit: (inout PlaybackQueue) -> Void) {
        guard var queue else { return }
        edit(&queue)
        self.queue = queue
        updateNext()
        controls.update(self)
        checkpoint(force: true, queueChanged: true)
    }

    private func updateNext() {
        upcomingDurationMs = queue?.upcomingDurationMs ?? 0
        guard var queue, queue.advance(repeating: repeatMode, automatic: true) else {
            engine.prepareNext(nil)
            copies.next = []
            return
        }
        _ = queue.resumeStory(enteringFrom: self.queue?.item.bookId)
        engine.prepareNext(queue.item)
        var next = [queue.item]
        if queue.advance(repeating: repeatMode, automatic: true) { next.append(queue.item) }
        copies.next = next.filter { engine.fetchesTrack($0) }
    }

    private func clampedPosition(_ position: Int64) -> Int64 {
        max(0, min(position, durationMs > 0 ? durationMs : position))
    }

    private func handle(_ event: PlaybackEngine.Event) {
        switch event {
        case let .time(position, duration):
            if let duration, duration > 0 { durationMs = duration }
            let advanced = position > positionMs
            positionMs = clampedPosition(position)
            guard isPlaying else { return }
            copies.ask(connection)
            if let boundary = sleep.chapterMs, positionMs >= boundary {
                sleep.cancel()
                pause()
                seek(to: boundary)
            } else if advanced {
                lastPlayedAt = Date()
                if !heardItem, let queue { heard(queue.playedEntry) }
                heardItem = true
                savePosition(force: false)
                checkpoint(force: false)
            }
        case let .buffering(value):
            if buffering != value {
                buffering = value
                controls.update(self)
            }
        case .ended:
            itemEnded()
        case .failed:
            failed = true
            pauseForInterruption()
        }
    }

    private func itemEnded() {
        let sleeping = sleep.atEnd
        if sleeping { sleep.cancel() }
        if var queue, queue.advance(repeating: repeatMode, automatic: true, sleeping: sleeping) {
            savePosition(force: true, finished: self.queue?.item.bookId != queue.item.bookId)
            move(to: queue, autoplay: !sleeping)
        } else {
            savePosition(force: true, finished: true)
            finished = true
            isPlaying = false
            buffering = false
            checkpoint(force: true)
            controls.update(self)
        }
    }

    private func savePosition(force: Bool, finished: Bool = false) {
        guard let queue, let book = queue.progressBookId, finished || !self.finished else { return }
        progress.save(BookPosition(
            bookId: book, partId: queue.item.id, positionMs: positionMs, updatedAt: Date(),
            rate: Double(rate), finished: finished
        ), force: force)
    }

    private func checkpoint(force: Bool, queueChanged: Bool = false) {
        guard let queue else { return }
        let cursor = cursor
        history.remember(LocalPlaybackQueue(queue: queue, cursor: cursor))
        persistence.save(history, cursor: cursor, queueChanged: queueChanged, force: force)
    }
}
