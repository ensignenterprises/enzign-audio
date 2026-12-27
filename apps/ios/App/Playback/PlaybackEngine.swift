import AVFoundation
import EnzignCore
import Foundation

/// Owns the single audible AVPlayer and prepares one successor in its queue.
@MainActor
final class PlaybackEngine {
    enum Event {
        case time(position: Int64, duration: Int64?)
        case buffering(Bool)
        case ended
        case failed
    }

    var onEvent: (Event) -> Void = { _ in }
    var loader: MediaLoader?
    /** Audio kept on this device, which plays from its files. */
    var downloads: DownloadFolder?
    /** Stories to play cleaned up. */
    var cleanVoices: CleanVoices?

    private var player = AVQueuePlayer()
    private var timeObserver: Any?
    private var timeControlObserver: NSKeyValueObservation?
    private var playerStatusObserver: NSKeyValueObservation?
    private var itemObserver: NSKeyValueObservation?
    private var notifications: [NSObjectProtocol] = []
    private var source: QueueItem?
    /** A failed clean stream falls back only for this selection, leaving the saved choice intact. */
    private var originalVoicePath: String?
    private var next: QueueItem?
    private var prepared: (source: QueueItem, item: AVPlayerItem)?
    private var desiredRate: Float?
    private var positionMs: Int64 = 0
    /** Where playback was last asked to start. A track that ends at once reports position 0 instead. */
    private var startMs: Int64 = 0
    /** Tracks AVPlayer can't play as they are, which the server converts instead. */
    private var converted: Set<String> = []
    private var pendingSeek: Int64?
    private var seeking = false
    private var seekRevision = 0
    private var recovery = PlaybackRetry()
    private var retryTask: Task<Void, Never>?
    private var watchdog: Task<Void, Never>?
    private let clock = ContinuousClock()
    private var lastProgress: ContinuousClock.Instant?

    init() {
        configurePlayer()
        observe(AVPlayerItem.didPlayToEndTimeNotification) { engine, _ in engine.ended() }
        observe(AVPlayerItem.failedToPlayToEndTimeNotification) { engine, notice in
            engine.recoverIfPlaying(error: notice.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)
        }
        observe(AVPlayerItem.playbackStalledNotification) { engine, _ in engine.reportBuffering() }
    }

    private func configurePlayer() {
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .pause
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 2), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        timeControlObserver = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.reportBuffering() }
        }
        playerStatusObserver = player.observe(\.status, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in
                guard let self, self.player.status == .failed else { return }
                self.recoverIfPlaying(error: self.player.error)
            }
        }
    }

    deinit {
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        for observer in notifications { NotificationCenter.default.removeObserver(observer) }
        retryTask?.cancel()
        watchdog?.cancel()
    }

    func select(_ newSource: QueueItem?, at positionMs: Int64) {
        pause()
        itemObserver = nil
        seekRevision &+= 1
        self.positionMs = positionMs
        startMs = positionMs
        pendingSeek = positionMs > 0 ? positionMs : nil
        seeking = false
        source = newSource
        originalVoicePath = nil
        next = nil
        downloadAhead(nil)
        if let prepared, prepared.source == newSource, prepared.item.status != .failed {
            self.prepared = nil
            player.volume = prepared.source.playbackVolume
            player.advanceToNextItem()
            if player.currentItem === prepared.item { watch(prepared.item) }
            else { discardItems() }
        } else {
            discardItems()
        }
    }

    func prepareNext(_ source: QueueItem?) {
        guard next != source else { return }
        next = source
        if let prepared { player.remove(prepared.item) }
        prepared = nil
        downloadAhead(nil)
        prepareIfPlaying()
    }

    func play(at rate: Float) {
        guard source != nil else { return }
        let wasPaused = desiredRate == nil
        desiredRate = rate
        if wasPaused { startWatchdog() }
        guard retryTask == nil else { return }
        if player.status != .failed, let item = player.currentItem, item.status != .failed {
            startWhenPositioned(item)
        } else {
            openItem()
        }
        reportBuffering()
    }

    func pause() {
        desiredRate = nil
        retryTask?.cancel()
        retryTask = nil
        watchdog?.cancel()
        watchdog = nil
        recovery = PlaybackRetry()
        player.pause()
    }

    func seek(to positionMs: Int64) {
        self.positionMs = positionMs
        startMs = positionMs
        pendingSeek = positionMs
        seekRevision &+= 1
        seeking = false
        lastProgress = clock.now
        if let item = player.currentItem, item.status != .failed {
            startWhenPositioned(item)
        }
    }

    private func observe(_ name: Notification.Name, _ perform: @escaping @MainActor (PlaybackEngine, Notification) -> Void) {
        notifications.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] notice in
            MainActor.assumeIsolated {
                guard let self, let item = notice.object as? AVPlayerItem, item === self.player.currentItem else { return }
                perform(self, notice)
            }
        })
    }

    private func path(_ source: QueueItem) -> String {
        let converted = self.converted.contains(source.mediaPath)
        if let originalVoicePath, source == self.source {
            return converted ? MediaFormats.path(originalVoicePath, converted: true) : originalVoicePath
        }
        return MediaFormats.path(source.mediaPath, converted: converted, cleanVoice: cleansVoice(source))
    }

    private func cleansVoice(_ source: QueueItem) -> Bool { source.bookId.map { cleanVoices?.contains($0) == true } ?? false }

    /** Whether the track itself comes from the server, and not a download or a cleaned voice. */
    func fetchesTrack(_ source: QueueItem) -> Bool { !cleansVoice(source) && downloads?.media(path(source)) == nil }

    private func makeItem(_ source: QueueItem) -> AVPlayerItem? {
        guard let asset = downloaded(source) ?? streamed(source) else { return nil }
        let item = AVPlayerItem(asset: asset)
        item.audioTimePitchAlgorithm = .timeDomain
        item.preferredForwardBufferDuration = 120
        return item
    }

    /** The files have no name extension, so AVFoundation is told what they are. */
    private func downloaded(_ source: QueueItem) -> AVURLAsset? {
        downloads?.media(path(source)).map { AVURLAsset(url: $0.file, options: [AVURLAssetOverrideMIMETypeKey: $0.track.type]) }
    }

    private func streamed(_ source: QueueItem) -> AVURLAsset? {
        guard let loader, let url = MediaLoader.url(for: path(source)) else { return nil }
        let asset = AVURLAsset(url: url)
        asset.resourceLoader.setDelegate(loader, queue: loader.queue)
        return asset
    }

    private func openItem() {
        discardItems()
        if player.status == .failed {
            if let timeObserver { player.removeTimeObserver(timeObserver) }
            timeControlObserver = nil
            playerStatusObserver = nil
            player = AVQueuePlayer()
            configurePlayer()
        }
        guard let source, let item = makeItem(source) else {
            fail()
            return
        }
        player.volume = source.playbackVolume
        player.insert(item, after: nil)
        watch(item)
        startWhenPositioned(item)
    }

    private func discardItems() {
        itemObserver = nil
        seekRevision &+= 1
        seeking = false
        prepared = nil
        player.removeAllItems()
    }

    private func watch(_ item: AVPlayerItem) {
        itemObserver = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            let id = ObjectIdentifier(item)
            Task { @MainActor in
                guard let self, let item = self.player.currentItem, ObjectIdentifier(item) == id else { return }
                if item.status == .failed { self.recoverIfPlaying(error: item.error) }
                else if item.status == .readyToPlay { self.startWhenPositioned(item) }
            }
        }
    }

    private func startWhenPositioned(_ item: AVPlayerItem) {
        if let pendingSeek {
            guard item.status == .readyToPlay, !seeking else { return }
            seeking = true
            player.pause()
            let revision = seekRevision
            let target = milliseconds(item.duration).map { min($0, pendingSeek) } ?? pendingSeek
            let time = CMTime(value: target, timescale: 1000)
            player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] completed in
                Task { @MainActor in
                    guard let self, self.seekRevision == revision else { return }
                    self.seeking = false
                    if completed {
                        self.pendingSeek = nil
                        self.startPlayer()
                    } else if self.desiredRate != nil {
                        self.recoverIfPlaying()
                    }
                }
            }
            reportBuffering()
        } else {
            startPlayer()
        }
    }

    private func startPlayer() {
        guard let desiredRate else { return }
        player.defaultRate = desiredRate
        player.play()
    }

    private func tick() {
        guard let item = player.currentItem, pendingSeek == nil, item.status == .readyToPlay,
              let position = milliseconds(player.currentTime()) else { return }
        let advanced = position - positionMs
        positionMs = position
        if desiredRate != nil, player.timeControlStatus == .playing, advanced > 0 {
            lastProgress = clock.now
            recovery.advanced(by: advanced)
            prepareIfPlaying()
        }
        onEvent(.time(position: position, duration: milliseconds(item.duration)))
    }

    private func milliseconds(_ time: CMTime) -> Int64? {
        guard time.isNumeric, time.seconds >= 0 else { return nil }
        return Int64(exactly: (time.seconds * 1000).rounded(.towardZero))
    }

    private func prepareIfPlaying() {
        guard let current = player.currentItem, player.timeControlStatus == .playing, desiredRate != nil,
              prepared == nil, let next, hasHeadStart(current), let item = makeItem(next), player.canInsert(item, after: current) else { return }
        // A long audiobook part streams instead; its transcode has no length to check a limit against.
        if next.durationMs <= 3_600_000 { downloadAhead(next) }
        player.insert(item, after: current)
        prepared = (next, item)
    }

    private func downloadAhead(_ next: QueueItem?) {
        let missing = next.map { path($0) }.flatMap { downloads?.media($0) == nil ? $0 : nil }
        loader?.prefetch(missing, playing: source.map { path($0) })
    }

    /** On a slow connection the current track gets the bandwidth until it is well ahead. */
    private func hasHeadStart(_ item: AVPlayerItem) -> Bool {
        let now = item.currentTime()
        guard let range = item.loadedTimeRanges.map(\.timeRangeValue).first(where: { $0.containsTime(now) }) else { return false }
        let remaining = item.duration.isNumeric ? max(0, (item.duration - now).seconds - 1) : .infinity
        return (range.end - now).seconds >= min(30, remaining)
    }

    private func reportBuffering() {
        onEvent(.buffering(desiredRate != nil && (pendingSeek != nil || player.timeControlStatus != .playing)))
    }

    private func startWatchdog() {
        watchdog?.cancel()
        lastProgress = clock.now
        let started = clock.now
        watchdog = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
                guard let self, !Task.isCancelled, let lastProgress = self.lastProgress, self.desiredRate != nil else { return }
                guard lastProgress.duration(to: self.clock.now) >= .seconds(30) else { continue }
                // A long transcode can still be making byte progress before AVFoundation can seek or play it.
                if let source = self.source, started.duration(to: self.clock.now) < .seconds(600),
                   self.loader?.isReceivingTranscode(self.path(source)) == true { continue }
                self.recoverIfPlaying()
                return
            }
        }
    }

    private func ended() {
        guard desiredRate != nil else { return }
        // AVPlayer ends some files at once, such as 32-bit FLAC or an MP3 with other data in front.
        if loadFailure == nil, endedAtOnce, playDownloadedOriginal(from: startMs) || playConverted(from: startMs) { return }
        tick()
        guard desiredRate != nil else { return }
        // AVPlayer also reports an end where an interrupted download stopped. Reconnect there instead of skipping.
        if let error = loadFailure {
            recoverIfPlaying(error: error)
            return
        }
        pause()
        onEvent(.ended)
    }

    /** A track that played for a while and ended early really is short. */
    private var endedAtOnce: Bool {
        guard let source else { return false }
        let position = milliseconds(player.currentTime()) ?? positionMs
        return position < startMs + 2000 && position < source.durationMs / 10
    }

    private var loadFailure: Error? {
        (player.currentItem?.asset as? AVURLAsset).flatMap { loader?.failures.error(for: $0.resourceLoader) }
    }

    private func playDownloadedOriginal(from position: Int64) -> Bool {
        guard let source, let original = downloads?.originalForCleanVoice(path(source)) else { return false }
        originalVoicePath = original
        reopen(source, from: position)
        return true
    }

    /** Reopens the current track as the server's conversion, once per track. */
    private func playConverted(from position: Int64) -> Bool {
        guard let source, converted.insert(source.mediaPath).inserted else { return false }
        reopen(source, from: position)
        return true
    }

    private func reopen(_ source: QueueItem, from position: Int64) {
        positionMs = position
        pendingSeek = position > 0 ? position : nil
        // AVPlayer may already have reported a position or length that the original doesn't have.
        onEvent(.time(position: position, duration: source.durationMs))
        startWatchdog()
        openItem()
        reportBuffering()
    }

    private func recoverIfPlaying(error: Error? = nil) {
        guard desiredRate != nil, retryTask == nil else { return }
        if playDownloadedOriginal(from: max(positionMs, startMs)) { return }
        if let error, loadFailure == nil, Self.isUndecodable(error), playConverted(from: max(positionMs, startMs)) { return }
        watchdog?.cancel()
        watchdog = nil
        guard Self.isRetryable(error), let delay = recovery.nextDelay() else {
            fail()
            return
        }
        player.pause()
        discardItems()
        pendingSeek = positionMs > 0 ? positionMs : nil
        retryTask = Task { [weak self] in
            do { try await Task.sleep(for: delay) } catch { return }
            guard let self, !Task.isCancelled, self.desiredRate != nil else { return }
            self.retryTask = nil
            self.startWatchdog()
            self.openItem()
            self.reportBuffering()
        }
        reportBuffering()
    }

    private func fail() {
        pause()
        discardItems()
        pendingSeek = positionMs > 0 ? positionMs : nil
        onEvent(.failed)
    }

    /** AVFoundation rejected the audio itself, rather than losing the connection or its media service. */
    private static func isUndecodable(_ error: Error) -> Bool {
        let error = error as NSError
        let interrupted = [AVError.Code.mediaServicesWereReset, .operationInterrupted].map(\.rawValue)
        guard error.domain == AVFoundationErrorDomain, !interrupted.contains(error.code) else { return false }
        guard let underlying = error.userInfo[NSUnderlyingErrorKey] as? NSError else { return true }
        return ![NSURLErrorDomain, MediaHTTPError.errorDomain].contains(underlying.domain)
    }

    private static func isRetryable(_ error: Error?, depth: Int = 0) -> Bool {
        guard depth < 8, let error = error as NSError? else { return true }
        if error.domain == MediaHTTPError.errorDomain {
            return error.code == 408 || error.code == 429 || (500...599).contains(error.code)
        }
        if error.domain == NSURLErrorDomain {
            let transient: [URLError.Code] = [
                .timedOut, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed, .notConnectedToInternet,
                .networkConnectionLost, .resourceUnavailable, .internationalRoamingOff, .dataNotAllowed,
            ]
            return transient.contains { $0.rawValue == error.code }
        }
        if let underlying = error.userInfo[NSUnderlyingErrorKey] as? Error {
            return isRetryable(underlying, depth: depth + 1)
        }
        return error.domain != AVFoundationErrorDomain || [
            AVError.Code.unknown.rawValue, AVError.Code.mediaServicesWereReset.rawValue,
        ].contains(error.code)
    }
}
