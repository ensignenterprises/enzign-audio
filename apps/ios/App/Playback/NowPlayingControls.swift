import AVFoundation
import EnzignCore
import MediaPlayer
import SwiftUI

/** The lock screen, Control Center and headphone controls for [PlaybackModel]. */
@MainActor
final class NowPlayingControls {
    weak var narrator: ReaderNarrator?
    /** Where the connected library's covers come from. */
    var library: LibraryArtwork<UIImage>?
    private var artworkTitle: String?
    private var artworkItem: CoverItem?
    private var artwork: MPMediaItemArtwork?
    private var artworkLoad: Task<Void, Never>?

    func attach(_ playback: PlaybackModel) {
        let center = MPRemoteCommandCenter.shared()
        register(center.playCommand, playback) { reader, player in
            if let reader { reader.play() } else { player.resume() }
        }
        register(center.pauseCommand, playback) { reader, player in
            if let reader { reader.pause() } else { player.pause() }
        }
        register(center.togglePlayPauseCommand, playback) { reader, player in
            if let reader { reader.toggle() } else { player.togglePlay() }
        }
        register(center.nextTrackCommand, playback) { reader, player in
            if let reader { reader.skip(forward: true) } else { player.next() }
        }
        register(center.previousTrackCommand, playback) { reader, player in
            if let reader { reader.skip(forward: false) } else { player.previous() }
        }
        center.skipForwardCommand.preferredIntervals = [30]
        register(center.skipForwardCommand, playback) { reader, player in
            if reader == nil { player.skip(seconds: 30) }
        }
        center.skipBackwardCommand.preferredIntervals = [15]
        register(center.skipBackwardCommand, playback) { reader, player in
            if reader == nil { player.skip(seconds: -15) }
        }
        center.changePlaybackPositionCommand.addTarget { [weak self, weak playback] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let position = Int64(event.positionTime * 1000)
            Task { @MainActor [weak self, weak playback] in
                if self?.narrator?.controlsSession == nil { playback?.seek(to: position) }
            }
            return .success
        }
    }

    private func register(
        _ command: MPRemoteCommand, _ playback: PlaybackModel,
        perform: @escaping @MainActor @Sendable (ReaderNarrator?, PlaybackModel) -> Void
    ) {
        command.addTarget { [weak self, weak playback] _ in
            Task { @MainActor [weak self, weak playback] in
                guard let self, let playback else { return }
                let reader = narrator.flatMap { $0.controlsSession != nil ? $0 : nil }
                perform(reader, playback)
            }
            return .success
        }
    }

    func update(_ playback: PlaybackModel) {
        if let narrator, let document = narrator.controlsSession?.document, let at = narrator.position {
            let center = MPRemoteCommandCenter.shared()
            center.skipForwardCommand.isEnabled = false
            center.skipBackwardCommand.isEnabled = false
            center.changePlaybackPositionCommand.isEnabled = false
            center.nextTrackCommand.isEnabled = true
            center.previousTrackCommand.isEnabled = true
            MPNowPlayingInfoCenter.default().nowPlayingInfo = [
                MPMediaItemPropertyTitle: document.book.title,
                MPMediaItemPropertyArtist: document.chapters[at.chapter].title,
                MPNowPlayingInfoPropertyPlaybackRate: narrator.isPlaying ? Double(narrator.speed) : 0,
                MPNowPlayingInfoPropertyDefaultPlaybackRate: Double(narrator.speed),
                MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            ]
            MPNowPlayingInfoCenter.default().playbackState = narrator.isPlaying ? .playing : .paused
            return
        }
        guard let queue = playback.queue else { return clear() }
        let item = queue.item
        let center = MPRemoteCommandCenter.shared()
        // Books skip by time; music moves between tracks.
        center.changePlaybackPositionCommand.isEnabled = true
        center.skipForwardCommand.isEnabled = playback.isBook
        center.skipBackwardCommand.isEnabled = playback.isBook
        center.nextTrackCommand.isEnabled = queue.hasNext || playback.repeatMode == .all
        center.previousTrackCommand.isEnabled = true
        let title = item.collection ?? item.title
        if artworkTitle != title || artworkItem != item.cover {
            artworkTitle = title
            artworkItem = item.cover
            artwork = Self.drawnArtwork(title: title, book: playback.isBook)
            loadArtwork(item.cover, playback)
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: item.title,
            MPMediaItemPropertyPlaybackDuration: Double(playback.durationMs) / 1000,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(playback.positionMs) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: playback.isPlaying && !playback.buffering ? Double(playback.rate) : 0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: Double(playback.rate),
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        if let artist = item.artist { info[MPMediaItemPropertyArtist] = artist }
        if let collection = item.collection { info[MPMediaItemPropertyAlbumTitle] = collection }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = playback.isPlaying ? .playing : .paused
    }

    func clear() {
        artworkLoad?.cancel()
        artworkTitle = nil
        artworkItem = nil
        artwork = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        MPNowPlayingInfoCenter.default().playbackState = .stopped
    }

    /** Replaces the drawn cover with the library's own once it has loaded. */
    private func loadArtwork(_ item: CoverItem, _ playback: PlaybackModel) {
        artworkLoad?.cancel()
        guard let library else { return }
        artworkLoad = Task { [weak self, weak playback] in
            guard let image = await library.load(item), let self, let playback, artworkItem == item else { return }
            artwork = Self.mediaArtwork(image)
            update(playback)
        }
    }

    /** The generated cover, drawn once per collection for the lock screen. */
    private static func drawnArtwork(title: String, book: Bool) -> MPMediaItemArtwork? {
        let renderer = ImageRenderer(content: DrawnCover(title: title, book: book).frame(width: 600, height: 600))
        renderer.scale = 1
        return renderer.uiImage.map(mediaArtwork)
    }

    /** Not on the main actor: the system asks for the picture from its own queue. */
    private nonisolated static func mediaArtwork(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }
}

/** Pauses and resumes around calls and alarms, and pauses when headphones are unplugged. */
@MainActor
final class AudioSessionEvents {
    /** Whether playback was going when an interruption began, so only that playback resumes. */
    private var interrupted = false
    private var resumeAfterInterruption = false
    private var resumeReader = false
    weak var narrator: ReaderNarrator?

    func canStartPlayback() -> Bool {
        guard interrupted else { return true }
        // A suspended app can receive a delayed begin event without a matching end.
        do { try AVAudioSession.sharedInstance().setActive(true) }
        catch { return false }
        interrupted = false
        cancelResume()
        return true
    }

    func cancelResume() {
        resumeAfterInterruption = false
        resumeReader = false
    }

    func start(_ playback: PlaybackModel) {
        let center = NotificationCenter.default
        let session = AVAudioSession.sharedInstance()
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) {
            [weak self, weak playback] note in
            let info = note.userInfo
            MainActor.assumeIsolated {
                guard let self, let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
                if type == .began {
                    guard !self.interrupted else { return }
                    self.interrupted = true
                    self.resumeAfterInterruption = playback?.isPlaying ?? false
                    self.resumeReader = self.narrator?.isPlaying ?? false
                    playback?.pauseForInterruption()
                    self.narrator?.pause()
                    return
                }
                guard type == .ended, self.interrupted else { return }
                self.interrupted = false
                let resumeReader = self.resumeReader
                let resumePlayback = self.resumeAfterInterruption
                self.cancelResume()
                guard let options = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
                      AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
                else { return }
                if resumeReader, self.narrator?.controlsSession != nil { self.narrator?.play() }
                else if resumePlayback { playback?.resume() }
            }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) {
            [weak self, weak playback] note in
            let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            MainActor.assumeIsolated {
                if raw.flatMap(AVAudioSession.RouteChangeReason.init) == .oldDeviceUnavailable {
                    self?.narrator?.pause()
                    playback?.pause()
                }
            }
        }
    }

    func activate(spoken: Bool) {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: spoken ? .spokenAudio : .default, policy: .longFormAudio)
        try? session.setActive(true)
    }
}
