import EnzignCore
import SwiftUI

/** Seeks in what is playing. A song shows its whole wave when the server can measure it, otherwise a slider. */
struct PlayerSeekBar: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let track: String
    @State private var sliding: Double?
    /** Clears itself when the system takes the touch away, so the wave can't get stuck. */
    @GestureState private var dragged: Double?
    @State private var wave: SongWave?

    private var length: Double { Double(max(playback.durationMs, 1)) }
    private var moving: Double? { dragged.map { $0 * length } ?? sliding }
    private var shown: Int64 { Int64(moving ?? Double(playback.positionMs)) }

    /** The library inside this app has nothing to measure songs with. */
    private var measurable: Bool {
        !playback.isBook && !session.connection.onDevice && playback.durationMs <= SongWaves.longestMs
    }

    var body: some View {
        VStack(spacing: 4) {
            if measurable, wave?.unavailable != true { waveBar } else { slider }
            HStack {
                Text(elapsedTime(shown))
                Spacer()
                Text("-" + elapsedTime(max(0, playback.durationMs - shown)))
            }
            .font(.caption.monospacedDigit())
            .foregroundStyle(Theme.muted)
            if moving == nil, playback.remainingTimeMs > 0 {
                Text("\(elapsedTime(playback.remainingTimeMs)) left in queue at \(FullPlayerView.label(playback.rate))")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(Theme.muted)
            }
        }
        .task(id: measurable ? playback.durationMs : 0) {
            let duration = playback.durationMs
            guard measurable, duration > 0 else { return }
            let wave = self.wave ?? session.waves.wave(for: track)
            self.wave = wave
            let client = session.client
            await wave.load(durationMs: duration, from: playback.positionMs) { [track] start in
                try? await client.getTrackWaveform(path: .init(trackId: track), query: .init(startMs: start)).ok.body.json
            }
        }
    }

    private var slider: some View {
        Slider(
            value: Binding(get: { sliding ?? Double(playback.positionMs) }, set: { sliding = $0 }),
            in: 0...length,
            onEditingChanged: { editing in
                if !editing, let target = sliding {
                    playback.seek(to: Int64(target))
                    sliding = nil
                }
            }
        )
        .tint(Theme.gold)
    }

    private var waveBar: some View {
        GeometryReader { area in
            let width = max(1, area.size.width)
            SongWaveBars(wave: wave, position: Double(shown) / length, still: moving != nil)
                .contentShape(Rectangle())
                .gesture(SpatialTapGesture().onEnded { seek(Self.place($0.location.x, width)) })
                .gesture(
                    // A short distance first, so the page still scrolls from here.
                    DragGesture(minimumDistance: 8)
                        .updating($dragged) { value, place, _ in place = Self.place(value.location.x, width) }
                        .onEnded { seek(Self.place($0.location.x, width)) }
                )
        }
        .frame(height: 64)
        .accessibilityRepresentation {
            Slider(value: Binding(get: { Double(playback.positionMs) }, set: { playback.seek(to: Int64($0)) }), in: 0...length) {
                Text("Seek")
            }
        }
    }

    /** How far along the wave a touch is, from 0 to 1. */
    private static func place(_ x: CGFloat, _ width: CGFloat) -> Double { Double(min(1, max(0, x / width))) }

    private func seek(_ place: Double) { playback.seek(to: Int64(place * length)) }
}

/** The whole song as bars. The one being heard moves with the music. */
private struct SongWaveBars: View {
    @Environment(PlaybackModel.self) private var playback
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let wave: SongWave?
    let position: Double
    /** While a finger moves it, only the place changes. */
    let still: Bool
    @State private var sampledAt = Date()

    var body: some View {
        let heights: [Double?] = wave?.heights(durationMs: playback.durationMs) ?? Array(repeating: nil, count: SongWave.bars)
        let live = playback.isPlaying && !playback.buffering && !still && !reduceMotion
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !live)) { clock in
            let ahead = live ? min(500, max(0, clock.date.timeIntervalSince(sampledAt) * 1000)) * Double(playback.rate) : 0
            let pulse = live ? wave?.pulse(at: playback.positionMs + Int64(ahead)) ?? 0 : 0
            Canvas { context, size in
                let step = size.width / CGFloat(heights.count)
                let current = min(heights.count - 1, max(0, Int(position * Double(heights.count))))
                for (index, level) in heights.enumerated() {
                    let swell: Double = index == current ? 1 + 0.35 * pulse : 1
                    let share: Double = min(1, (0.1 + 0.9 * (level ?? 0)) * swell)
                    let height = size.height * CGFloat(share)
                    let left = step * (CGFloat(index) + 0.21)
                    let bar = CGRect(x: left, y: (size.height - height) / 2, width: step * 0.58, height: height)
                    let color: Color = index < current ? Theme.gold : index == current ? Theme.ivory : Theme.muted.opacity(0.45)
                    context.fill(Path(roundedRect: bar, cornerRadius: step * 0.29), with: .color(color))
                }
            }
        }
        .onChange(of: playback.positionMs) { sampledAt = Date() }
    }
}
