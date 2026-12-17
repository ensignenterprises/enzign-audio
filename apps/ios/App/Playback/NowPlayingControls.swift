import AVFoundation
import MediaPlayer
import SwiftUI

/** The lock screen, Control Center and headphone controls for [PlaybackModel]. */
@MainActor
final class NowPlayingControls {
    private var artworkTitle: String?
    private var artwork: MPMediaItemArtwork?

    func attach(_ playback: PlaybackModel) {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak playback] _ in
            playback?.resume()
            return .success
        }
        center.pauseCommand.addTarget { [weak playback] _ in
            playback?.pause()
            return .success
        }
        center.togglePlayPauseCommand.addTarget { [weak playback] _ in
            playback?.togglePlay()
            return .success
        }
        center.nextTrackCommand.addTarget { [weak playback] _ in
            playback?.next()
            return .success
        }
        center.previousTrackCommand.addTarget { [weak playback] _ in
            playback?.previous()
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
        guard let queue = playback.queue else { return clear() }
        let item = queue.item
        let center = MPRemoteCommandCenter.shared()
        // Books skip by time; music moves between tracks.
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

    func cancelResume() {
        resumeAfterInterruption = false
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
                    return
                }
                guard self.resumeAfterInterruption,
                      let options = info?[AVAudioSessionInterruptionOptionKey] as? UInt,
                      AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
                else { return }
                self.resumeAfterInterruption = false
                playback?.resume()
            }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) {
            [weak playback] note in
            let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            MainActor.assumeIsolated {
                if raw.flatMap(AVAudioSession.RouteChangeReason.init) == .oldDeviceUnavailable { playback?.pause() }
            }
        }
    }

    func activate(spoken: Bool) {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: spoken ? .spokenAudio : .default, policy: .longFormAudio)
        try? session.setActive(true)
    }
}
