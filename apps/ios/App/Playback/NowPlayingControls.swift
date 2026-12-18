import AVFoundation
import MediaPlayer
import SwiftUI

/** The lock screen, Control Center and headphone controls for [PlaybackModel]. */
@MainActor
final class NowPlayingControls {
    weak var narrator: ReaderNarrator?
    private var artworkTitle: String?
    private var artwork: MPMediaItemArtwork?

    func attach(_ playback: PlaybackModel) {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self, weak playback] _ in
            if let reader = self?.narrator, reader.session != nil { reader.play() }
            else { playback?.resume() }
            return .success
        }
        center.pauseCommand.addTarget { [weak self, weak playback] _ in
            if let reader = self?.narrator, reader.session != nil { reader.pause() }
            else { playback?.pause() }
            return .success
        }
        center.togglePlayPauseCommand.addTarget { [weak self, weak playback] _ in
            if let reader = self?.narrator, reader.session != nil { reader.toggle() }
            else { playback?.togglePlay() }
            return .success
        }
        center.nextTrackCommand.addTarget { [weak self, weak playback] _ in
            if let reader = self?.narrator, reader.session != nil { reader.skip(forward: true) }
            else { playback?.next() }
            return .success
        }
        center.previousTrackCommand.addTarget { [weak self, weak playback] _ in
            if let reader = self?.narrator, reader.session != nil { reader.skip(forward: false) }
            else { playback?.previous() }
            return .success
        }
        center.skipForwardCommand.preferredIntervals = [30]
        center.skipForwardCommand.addTarget { [weak playback] _ in
            playback?.skip(seconds: 30)
            return .success
        }
        center.skipBackwardCommand.preferredIntervals = [15]
        center.skipBackwardCommand.addTarget { [weak playback] _ in
            playback?.skip(seconds: -15)
            return .success
        }
        center.changePlaybackPositionCommand.addTarget { [weak playback] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            playback?.seek(to: Int64(event.positionTime * 1000))
            return .success
        }
    }

    func update(_ playback: PlaybackModel) {
        if let narrator, let document = narrator.session?.document, let at = narrator.position {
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
        if artworkTitle != title {
            artworkTitle = title
            artwork = Self.artwork(title: title, book: playback.isBook)
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: item.title,
            MPMediaItemPropertyPlaybackDuration: Double(playback.durationMs) / 1000,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(playback.positionMs) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: playback.isPlaying ? Double(playback.rate) : 0,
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
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        MPNowPlayingInfoCenter.default().playbackState = .stopped
    }

    /** The generated cover, drawn once per collection for the lock screen. */
    private static func artwork(title: String, book: Bool) -> MPMediaItemArtwork? {
        let renderer = ImageRenderer(content: CoverArt(title: title, book: book).frame(width: 600, height: 600))
        renderer.scale = 1
        guard let image = renderer.uiImage else { return nil }
        return MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }
}

/** Pauses and resumes around calls and alarms, and pauses when headphones are unplugged. */
@MainActor
final class AudioSessionEvents {
    /** Whether playback was going when an interruption began, so only that playback resumes. */
    private var resumeAfterInterruption = false
    private var resumeReader = false
    weak var narrator: ReaderNarrator?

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
                guard let self, let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt else { return }
                if AVAudioSession.InterruptionType(rawValue: raw) == .began {
                    self.resumeAfterInterruption = playback?.isPlaying ?? false
                    self.resumeReader = self.narrator?.isPlaying ?? false
                    self.narrator?.pause()
                    return
                }
                let resumeReader = self.resumeReader
                let resumePlayback = self.resumeAfterInterruption
                self.cancelResume()
                guard let options = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
                      AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
                else { return }
                if resumeReader, self.narrator?.session != nil { self.narrator?.play() }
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
