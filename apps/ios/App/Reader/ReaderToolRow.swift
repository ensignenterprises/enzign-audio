import EnzignCore
import SwiftUI

/** Listening and the line guide, with the way back in the middle while looking around. */
struct ReaderToolRow<WayBack: View>: View {
    let controls: ReaderControls
    @ViewBuilder let wayBack: WayBack

    var body: some View {
        HStack(spacing: 4) {
            controls.speakButton
            controls.guideButton
            Spacer(minLength: 0)
            wayBack
            Spacer(minLength: 0)
            controls.speedMenu
            controls.sleepMenu
        }
        .foregroundStyle(Theme.muted)
        .padding(.horizontal, 12)
    }
}

struct ReaderWayBack: View {
    let home: ReaderPosition
    let back: () -> Void
    let stay: () -> Void

    var body: some View {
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
