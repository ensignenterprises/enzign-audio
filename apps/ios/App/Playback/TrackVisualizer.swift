import EnzignAPI
import SwiftUI

/** The server measures only owned files. A server without waveform support leaves the cover alone. */
struct TrackVisualizer: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let track: String
    @State private var waveform: Components.Schemas.TrackWaveform?
    @State private var sampledAt = Date()

    private var start: Int64 { playback.positionMs / 60_000 * 60_000 }

    var body: some View {
        Group {
            if let wave = waveform, wave.intervalMs > 0, !wave.levels.isEmpty {
                TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !playback.isPlaying || playback.buffering)) { clock in
                    let delta = min(500.0, max(0, clock.date.timeIntervalSince(sampledAt) * 1000))
                    let advance = playback.isPlaying && !playback.buffering ? Int64(delta * Double(playback.rate)) : 0
                    let at = min(playback.positionMs, Int64.max - 10_000) + advance
                    Canvas { context, size in
                        let step = size.width / 49
                        for i in -24...24 {
                            let ms = at + Int64(i * wave.intervalMs)
                            let level = wave.level(at: ms)
                            let height = max(2, size.height * level)
                            let x = size.width / 2 + CGFloat(i) * step
                            let rect = CGRect(x: x - step * 0.275, y: (size.height - height) / 2,
                                              width: step * 0.55, height: height)
                            context.fill(Path(roundedRect: rect, cornerRadius: step / 2),
                                         with: .color(i <= 0 ? Theme.gold : Theme.muted.opacity(0.55)))
                        }
                    }
                }
                .frame(height: 42)
                .accessibilityHidden(true)
            } else {
                Color.clear.frame(height: 0)
            }
        }
        .onChange(of: playback.positionMs) { sampledAt = Date() }
        .task(id: start) {
            let offset = start
            do {
                let response = try await session.client.getTrackWaveform(
                    path: .init(trackId: track), query: .init(startMs: offset)
                ).ok.body.json
                try Task.checkCancellation()
                guard response.startMs >= 0, response.intervalMs == 50, response.levels.count <= 1280,
                      response.levels.allSatisfy({ (0...255).contains($0) }) else {
                    waveform = nil
                    return
                }
                waveform = response
            } catch {
                if !Task.isCancelled { waveform = nil }
            }
        }
    }
}

private extension Components.Schemas.TrackWaveform {
    func level(at ms: Int64) -> CGFloat {
        guard ms >= startMs, intervalMs > 0 else { return 0 }
        let step = Int64(intervalMs)
        let index = Int((ms - startMs) / step)
        guard levels.indices.contains(index) else { return 0 }
        let sample = levels[index]
        let next = levels[min(index + 1, levels.count - 1)]
        let fraction = CGFloat((ms - startMs) % step) / CGFloat(step)
        return min(1, max(0, (CGFloat(sample) + CGFloat(next - sample) * fraction) / 255))
    }
}
