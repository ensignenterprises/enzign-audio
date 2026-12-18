import AVFoundation
import EnzignAPI
import EnzignCore
import Foundation
import Observation

typealias LibraryAlbumDetail = Components.Schemas.LibraryAlbumDetail
typealias LibraryBookDetail = Components.Schemas.LibraryBookDetail

/**
 * The one owner of audible playback. It keeps the queue's order, drives an
 * AVPlayer for the current item, saves book positions on this device and
 * sends them to the server, and keeps the lock screen in step.
 */
@MainActor
@Observable
final class PlaybackModel {
    private(set) var queue: PlaybackQueue? { didSet { controls.update(self) } }
    var repeatMode: QueueRepeat = .off { didSet { controls.update(self) } }
    let sleep = PlayerSleep()
    private(set) var isPlaying = false
    private(set) var buffering = false
    private(set) var failed = false
    private(set) var positionMs: Int64 = 0
    private(set) var durationMs: Int64 = 0
    private(set) var rate: Float = 1
    var showPlayer = false
    private var positionRevision = 0
    @ObservationIgnored var willPlay: () -> Void = {}

    private let player = AVPlayer()
    @ObservationIgnored private var loader: MediaLoader?
    @ObservationIgnored private var connection: DeviceConnection?
    @ObservationIgnored private var positions: PositionLog?
    @ObservationIgnored private var flushTask: Task<Void, Never>?
    @ObservationIgnored private var flushAgain = false
    @ObservationIgnored private var pendingStartMs: Int64?
    @ObservationIgnored private var playAfterStart = false
    @ObservationIgnored private var lastSaved = Date.distantPast
    @ObservationIgnored private var bookFinished = false
    @ObservationIgnored private var observers: [NSKeyValueObservation] = []
    @ObservationIgnored private var itemObserver: NSKeyValueObservation?
    private let controls = NowPlayingControls()
    private let audio = AudioSessionEvents()

    init() {
        player.automaticallyWaitsToMinimizeStalling = true
        player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 2), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        observers.append(player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            Task { @MainActor in self?.statusChanged(status) }
        })
        NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) {
            [weak self] note in
            let item = note.object as AnyObject?
            MainActor.assumeIsolated { self?.itemEnded(item) }
        }
        controls.attach(self)
        audio.start(self)
    }

    func attachNarrator(_ narrator: ReaderNarrator) {
        controls.narrator = narrator
        audio.narrator = narrator
        narrator.activateAudio = { [weak self] in self?.audio.activate(spoken: true) }
        narrator.updateControls = { [weak self] in
            if let self { controls.update(self) }
        }
    }

    /** Uses [connection] for media from now on; playback of the previous server stops. */
    func attach(_ connection: DeviceConnection?, positions: PositionLog?) {
        guard connection !== self.connection else { return }
        stop()
        flushTask?.cancel()
        flushTask = nil
        flushAgain = false
        showPlayer = false
        loader?.close()
        self.connection = connection
        self.positions = positions
        positionRevision &+= 1
        loader = connection.map { MediaLoader(routes: $0.routes) }
        flushPositions()
    }

    var isBook: Bool { queue?.isBook ?? false }
    var cues: [PlaybackCue] { queue?.cues ?? [] }
    var currentCue: Int? { queue?.currentCue(in: cues, positionMs: positionMs) }

    /** Where this device last was in a book, if anywhere. */
    func savedPosition(book: String) -> BookPosition? {
        positions?.position(book: book)
    }

    func savedPositions(books: [String]) -> [String: BookPosition] {
        _ = positionRevision
        return positions?.positions(books: books) ?? [:]
    }

    func playAlbum(_ detail: LibraryAlbumDetail, at index: Int) {
        let items = detail.tracks.map { QueueItem(track: $0, artist: detail.album.artist, collection: detail.album.title, albumId: detail.album.id) }
        rate = 1
        start(PlaybackQueue(items: items, start: index), at: 0)
    }

    func playBook(_ detail: LibraryBookDetail, at index: Int, positionMs: Int64 = 0) {
        let items = detail.parts.map {
            QueueItem(track: $0, artist: detail.book.author ?? detail.book.artist, collection: detail.book.title, bookId: detail.book.id)
        }
        if let saved = savedPosition(book: detail.book.id) { rate = Float(saved.rate) }
        start(PlaybackQueue(items: items, start: index), at: positionMs)
    }

    /** Plays a playlist or favorites' tracks from [index], shuffled when asked. */
    func playTracks(_ tracks: [LibraryTrack], at index: Int, shuffle: Bool = false) {
        guard tracks.indices.contains(index) else { return }
        let items = tracks.map { QueueItem(track: $0, artist: nil, collection: nil) }
        rate = 1
        start(PlaybackQueue(items: items, start: index, shuffle: shuffle), at: 0)
    }

    func playSpokenFolder(_ tracks: [LibraryTrack], at index: Int) {
        guard tracks.indices.contains(index) else { return }
        let items = tracks.map { QueueItem(track: $0, artist: nil, collection: nil, bookId: $0.bookId) }
        start(PlaybackQueue(items: items, start: index), at: 0)
    }

    func playStoryFolder(_ stories: [LibraryBookDetail], at selected: Int, positions: [String: BookPosition]) {
        let entry = PlaybackQueue.storyFolder(stories, start: selected, positions: positions)
        start(entry.queue, at: entry.positionMs, rate: entry.rate)
    }

    func togglePlay() {
        isPlaying ? pause() : resume()
    }

    func resume() {
        guard queue != nil else { return }
        if player.currentItem == nil || failed { load(at: positionMs) }
        if pendingStartMs != nil {
            playAfterStart = true
            isPlaying = true
            buffering = true
            return
        }
        queue?.beginPlayback()
        willPlay()
        audio.activate(spoken: isBook)
        player.playImmediately(atRate: rate)
    }

    func pause() {
        audio.cancelResume()
        playAfterStart = false
        isPlaying = false
        buffering = false
        player.pause()
        savePosition(force: true)
    }

    func stop() {
        sleep.cancel()
        repeatMode = .off
        savePosition(force: true)
        player.replaceCurrentItem(with: nil)
        queue = nil
        pendingStartMs = nil
        playAfterStart = false
        isPlaying = false
        buffering = false
        positionMs = 0
        durationMs = 0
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

    private func move(to destination: PlaybackQueue, autoplay: Bool = true) {
        var destination = destination
        let start = destination.resumeStory(enteringFrom: queue?.item.bookId)
        queue = destination
        load(at: start)
        if autoplay { resume() } else { pause() }
    }

    func seek(to milliseconds: Int64) {
        bookFinished = false
        let target = max(0, min(milliseconds, durationMs > 0 ? durationMs : milliseconds))
        positionMs = target
        if pendingStartMs != nil {
            pendingStartMs = target
            if let item = player.currentItem, item.status == .readyToPlay { seekToStart(of: item) }
        } else {
            player.seek(to: CMTime(value: target, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        controls.update(self)
        savePosition(force: true)
    }

    func skip(seconds: Int64) {
        seek(to: positionMs + seconds * 1000)
    }

    func setRate(_ newRate: Float) {
        rate = newRate
        if isPlaying { player.rate = newRate }
        controls.update(self)
        savePosition(force: true)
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
        self.queue = queue
        load(at: cue.positionMs)
        resume()
    }

    func setShuffle(_ on: Bool) {
        queue?.setShuffle(on)
    }

    func enqueue(_ track: LibraryTrack, next: Bool) {
        if queue == nil { playTracks([track], at: 0) }
        else { queue?.enqueue(track, next: next) }
    }

    func moveTrack(from: Int, to: Int) { queue?.move(from: from, to: to) }
    func removeTrack(at index: Int) { queue?.remove(at: index) }

    func snapshot(for source: DeviceConnection) -> Components.Schemas.QueueSnapshot? {
        guard source === connection else { return nil }
        return queue?.snapshot(at: positionMs, rate: rate, repeating: repeatMode)
    }

    func restore(_ saved: Components.Schemas.PlaybackQueue, from source: DeviceConnection) -> Bool {
        guard source === connection, let restored = PlaybackQueue(saved: saved) else { return false }
        start(restored, at: saved.snapshot.positionMs, rate: saved.snapshot.playbackRate)
        repeatMode = saved.snapshot.repeatMode
        return true
    }

    private func start(_ newQueue: PlaybackQueue, at milliseconds: Int64, rate newRate: Float? = nil) {
        savePosition(force: true)
        repeatMode = .off
        if let newRate { rate = newRate }
        queue = newQueue
        load(at: milliseconds)
        resume()
    }

    private func load(at milliseconds: Int64) {
        guard let item = queue?.item, let loader,
              let url = MediaLoader.url(for: MediaFormats.path(item.mediaPath))
        else {
            failed = true
            return
        }
        if sleep.atEnd { sleep.cancel() }
        failed = false
        bookFinished = false
        positionMs = milliseconds
        durationMs = item.durationMs
        pendingStartMs = milliseconds > 0 ? milliseconds : nil
        playAfterStart = false
        let asset = AVURLAsset(url: url)
        asset.resourceLoader.setDelegate(loader, queue: loader.queue)
        let playerItem = AVPlayerItem(asset: asset)
        playerItem.audioTimePitchAlgorithm = .timeDomain
        itemObserver = playerItem.observe(\.status, options: [.new]) { [weak self] item, _ in
            let status = item.status
            let id = ObjectIdentifier(item)
            Task { @MainActor in self?.itemStatusChanged(status, itemID: id) }
        }
        player.replaceCurrentItem(with: playerItem)
        controls.update(self)
    }

    private func itemStatusChanged(_ status: AVPlayerItem.Status, itemID: ObjectIdentifier) {
        guard let item = player.currentItem, ObjectIdentifier(item) == itemID else { return }
        switch status {
        case .readyToPlay:
            seekToStart(of: item)
        case .failed:
            failed = true
            isPlaying = false
            buffering = false
        default:
            break
        }
    }

    private func seekToStart(of item: AVPlayerItem) {
        guard let start = pendingStartMs else { return }
        let id = ObjectIdentifier(item)
        player.seek(to: CMTime(value: start, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] completed in
            Task { @MainActor in
                guard completed, let self, let item = self.player.currentItem, ObjectIdentifier(item) == id,
                      self.pendingStartMs == start else { return }
                self.pendingStartMs = nil
                if self.playAfterStart { self.resume() }
            }
        }
    }

    private func statusChanged(_ status: AVPlayer.TimeControlStatus) {
        guard pendingStartMs == nil else { return }
        isPlaying = status != .paused
        buffering = status == .waitingToPlayAtSpecifiedRate
        controls.update(self)
    }

    private func tick() {
        guard let item = player.currentItem, pendingStartMs == nil else { return }
        let time = player.currentTime()
        if time.isNumeric { positionMs = Int64(time.seconds * 1000) }
        if item.duration.isNumeric, item.duration.seconds > 0 { durationMs = Int64(item.duration.seconds * 1000) }
        if isPlaying, let boundary = sleep.chapterMs, positionMs >= boundary {
            sleep.cancel()
            pause()
            seek(to: boundary)
        } else if isPlaying { savePosition(force: false) }
    }

    private func itemEnded(_ item: AnyObject?) {
        guard item === player.currentItem else { return }
        let sleeping = sleep.atEnd
        if sleeping { sleep.cancel() }
        if var queue, queue.advance(repeating: repeatMode, automatic: true, sleeping: sleeping) {
            if self.queue?.item.bookId != queue.item.bookId {
                savePosition(force: true, finished: true)
            }
            move(to: queue, autoplay: !sleeping)
        } else {
            savePosition(force: true, finished: true)
            bookFinished = true
            isPlaying = false
            player.pause()
        }
    }

    /** Saves the book position every few seconds while playing, and at once on changes. */
    private func savePosition(force: Bool, finished: Bool = false) {
        guard let item = queue?.item, let book = queue?.progressBookId,
              let positions, finished || !bookFinished else { return }
        guard force || Date().timeIntervalSince(lastSaved) >= 5 else { return }
        lastSaved = Date()
        positions.save(BookPosition(
            bookId: book, partId: item.id, positionMs: positionMs, updatedAt: Date(),
            rate: Double(rate), finished: finished
        ))
        positionRevision &+= 1
        flushPositions()
    }

    func flushPositions() {
        guard let positions, let client = connection?.client else { return }
        guard flushTask == nil else {
            flushAgain = true
            return
        }
        flushTask = Task { [weak self] in
            await positions.flush { position in
                _ = try await client.saveProgress(
                    path: .init(kind: .book, itemId: position.bookId), body: .json(position.update)
                )
            }
            guard !Task.isCancelled, let self else { return }
            self.flushTask = nil
            if self.flushAgain {
                self.flushAgain = false
                self.flushPositions()
            }
        }
    }
}
