import EnzignAPI
import EnzignCore
import SwiftUI

extension VoiceServer {
    init(client: Client) {
        self.init(
            cleansVoices: { try await client.getSystemInfo().ok.body.json.capabilities.contains("voice-cleanup") },
            prepare: { part, position in
                let answer = try await client.prepareCleanVoice(
                    path: .init(trackId: part), body: .json(.init(positionMs: position))
                )
                guard case let .ok(clean) = answer else { throw VoiceRefused() }
                return try clean.body.json.ready
            }
        )
    }
}

/** Switches the story being played to its cleaned recording and back. */
struct VoiceCleanupControl: View {
    let voice: VoiceCleanup
    let book: String
    let isPlaying: Bool

    var body: some View {
        VStack(spacing: 4) {
            if voice.preparing == book {
                HStack(spacing: 12) {
                    ProgressView().tint(Theme.muted)
                    Text(Self.preparing).foregroundStyle(Theme.muted)
                    if !isPlaying { Button("Keep listening") { voice.keepListening() } }
                    Button("Cancel") { voice.turnOff() }
                }
            } else if voice.canToggle(book) {
                let on = voice.isOn(book)
                Button { on ? voice.turnOff() : voice.turnOn() } label: {
                    Label("Clean up voice", systemImage: on ? "checkmark.circle.fill" : "waveform")
                }
                .buttonStyle(.bordered)
                .tint(on ? Theme.gold : Theme.muted)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
            if voice.failed == book {
                Text("Couldn’t clean up this recording. You’re hearing the original.")
                    .font(.caption).foregroundStyle(Theme.error)
            }
        }
        .task(id: book) { await voice.checkAvailability() }
    }

    static let preparing = "Cleaning up…"
}
