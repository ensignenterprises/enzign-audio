import SwiftUI
import UIKit

/** How to get music onto this device before the app can add it. */
struct ImportSteps: View {
    private var device: String { UIDevice.current.model }

    private var steps: [String] {
        [
            "Connect this \(device) to the computer with a cable, and unlock it.",
            "On a Mac, open Finder, choose your \(device), then Files. On Windows, open Apple Devices, choose your \(device), "
                + "then Files. In iTunes it’s called File Sharing.",
            "Drag your songs or folders onto Enzign Archive. Keep the parts of an audiobook in a folder.",
            "Back here, open Add music. Your files are waiting there.",
        ]
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Is your music on a computer?").font(.headline).foregroundStyle(Theme.ivory).accessibilityAddTraits(.isHeader)
            ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Text("\(index + 1).").foregroundStyle(Theme.gold)
                    Text(step).foregroundStyle(Theme.muted)
                }
                .accessibilityElement(children: .combine)
            }
            Text("Music in iCloud Drive or on a USB drive works too: choose it in Add music.").foregroundStyle(Theme.muted)
        }
        .font(.subheadline)
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
