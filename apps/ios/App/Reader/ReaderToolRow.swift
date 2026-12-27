import EnzignCore
import SwiftUI

/** Listening and the line guide, with the way back in the middle while looking around. */
struct ReaderToolRow: View {
    let narrator: ReaderNarrator
    let speaking: Bool
    let guide: Bool
    let home: ReaderPosition?
    let speak: () -> Void
    let toggleGuide: () -> Void
    let back: () -> Void
    let stay: () -> Void
    let customSpeed: () -> Void

    var body: some View {
        HStack(spacing: 4) {
            Button(speaking ? "Pause" : "Read aloud", systemImage: speaking ? "pause.fill" : "speaker.wave.2", action: speak)
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                .foregroundStyle(speaking ? Theme.gold : Theme.muted)
                .disabled(narrator.voices.isEmpty)
            Button("Line guide", systemImage: "rectangle.center.inset.filled", action: toggleGuide)
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                .foregroundStyle(guide ? Theme.ivory : Theme.muted)
                .background(guide ? Theme.surfaceVariant : .clear, in: RoundedRectangle(cornerRadius: 8))
                .accessibilityAddTraits(guide ? .isSelected : [])
            Spacer(minLength: 0)
            if let home { wayBack(home) }
            Spacer(minLength: 0)
            Menu("\(narrator.speed.formatted())×") {
                ForEach([Float(1), 1.25, 1.5, 2], id: \.self) { value in
                    Button("\(value.formatted())×") { narrator.rate(value) }
                }
                Button("Custom speed…", action: customSpeed)
            }
            .frame(minWidth: 44, minHeight: 44)
            Menu {
                ForEach(ReaderSleep.allCases, id: \.self) { value in
                    Button {
                        narrator.setSleep(value)
                    } label: {
                        if narrator.sleep == value { Label(value.rawValue, systemImage: "checkmark") }
                        else { Text(value.rawValue) }
                    }
                }
            } label: { Image(systemName: "moon.zzz").accessibilityLabel("Sleep timer") }
                .frame(minWidth: 44, minHeight: 44)
        }
        .foregroundStyle(Theme.muted)
        .padding(.horizontal, 12)
    }

    private func wayBack(_ home: ReaderPosition) -> some View {
        HStack(spacing: 0) {
            Button(action: back) {
                Label("Back \(home.percent)%", systemImage: "arrow.uturn.backward")
                    .labelStyle(.titleAndIcon).font(.footnote.weight(.semibold)).monospacedDigit().lineLimit(1).fixedSize()
                    .padding(.leading, 12).padding(.trailing, 4)
                    .frame(minHeight: 44)
            }
            .accessibilityLabel("Back to your place, \(home.percent) percent")
            Button("Stay here", systemImage: "xmark", action: stay)
                .labelStyle(.iconOnly).font(.footnote).frame(width: 40, height: 44)
        }
        .foregroundStyle(Theme.background)
        .background(Capsule().fill(Theme.ivory).padding(.vertical, 4))
    }
}
