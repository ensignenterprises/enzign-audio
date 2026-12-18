import EnzignCore
import SwiftUI

struct DrivingPlayerView: View {
    @Environment(PlaybackModel.self) private var playback
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                if let queue = playback.queue {
                    VStack(spacing: 24) {
                        Text(queue.item.title)
                            .font(Theme.serif(28)).foregroundStyle(Theme.ivory).multilineTextAlignment(.center)
                        Text("\(elapsedTime(playback.remainingTimeMs)) left in queue")
                            .font(.title3.monospacedDigit()).foregroundStyle(Theme.muted)
                        if playback.failed {
                            Text("Couldn’t play this track.").foregroundStyle(Theme.error)
                        } else if playback.buffering {
                            ProgressView("Buffering")
                        }
                        HStack(spacing: 12) {
                            if playback.isBook {
                                control("Back 15 seconds", image: "gobackward.15") { playback.skip(seconds: -15) }
                            } else {
                                control("Previous", image: "backward.fill") { playback.previous() }
                            }
                            control(playback.isPlaying ? "Pause" : "Play", image: playback.isPlaying ? "pause.fill" : "play.fill") {
                                playback.togglePlay()
                            }
                            .buttonStyle(.borderedProminent)
                            if playback.isBook {
                                control("Forward 30 seconds", image: "goforward.30") { playback.skip(seconds: 30) }
                            } else {
                                control("Next", image: "forward.fill") { playback.next() }
                                    .disabled(!queue.hasNext && playback.repeatMode != .all)
                            }
                        }
                        .buttonStyle(.bordered)
                        if playback.isBook { QuickAudioBookmark(minimumHeight: 56) }
                        SwitchPlaybackQueue(minimumHeight: 56)
                    }
                    .frame(maxWidth: 560)
                    .padding(24)
                    .frame(maxWidth: .infinity)
                }
            }
            .background(Theme.background)
            .navigationTitle("Driving controls")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
    }

    private func control(_ title: String, image: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: image)
                .font(.largeTitle)
                .frame(maxWidth: .infinity, minHeight: 76)
                .accessibilityLabel(title)
        }
    }
}

struct SwitchPlaybackQueue: View {
    @Environment(PlaybackModel.self) private var playback
    var minimumHeight: CGFloat = 32

    var body: some View {
        if let kind = playback.otherQueueKind {
            Button { playback.switchQueue() } label: {
                Label(kind == .music ? "Switch to music" : "Switch to audiobooks",
                      systemImage: kind == .music ? "music.note" : "headphones")
                    .frame(minHeight: minimumHeight)
            }
            .buttonStyle(.bordered)
        }
    }
}
