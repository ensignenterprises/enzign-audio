import SwiftUI

/** The Warm palette the Android app uses: near-black, gold and ivory. */
enum Theme {
    static let background = Color(red: 0x12 / 255, green: 0x10 / 255, blue: 0x0D / 255)
    static let surface = Color(red: 0x1C / 255, green: 0x19 / 255, blue: 0x15 / 255)
    static let surfaceVariant = Color(red: 0x2E / 255, green: 0x29 / 255, blue: 0x23 / 255)
    static let gold = Color(red: 0xD9 / 255, green: 0xA3 / 255, blue: 0x5B / 255)
    static let ivory = Color(red: 0xF1 / 255, green: 0xEB / 255, blue: 0xE1 / 255)
    static let muted = Color(red: 0xA5 / 255, green: 0x9C / 255, blue: 0x8D / 255)
    static let error = Color(red: 0xE5 / 255, green: 0x8C / 255, blue: 0x7A / 255)

    static func serif(_ size: CGFloat) -> Font {
        .system(size: size, weight: .regular, design: .serif)
    }
}

/** A centered panel with the app name, a message and up to two actions. */
struct Panel<Actions: View>: View {
    var message: String?
    var busy = false
    @ViewBuilder var actions: () -> Actions

    var body: some View {
        VStack(spacing: 20) {
            Spacer()
            Text("Enzign Archive")
                .font(Theme.serif(34))
                .foregroundStyle(Theme.ivory)
            if let message, !busy {
                Text(message)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(Theme.muted)
            }
            if busy {
                ProgressView().tint(Theme.ivory)
            } else {
                actions()
            }
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
    }
}

/** A message with a retry button, for a list that failed to load. */
struct RetryRow: View {
    let message: String
    let retry: () -> Void

    var body: some View {
        VStack(spacing: 8) {
            Text(message).foregroundStyle(Theme.muted)
            Button("Try again", action: retry)
        }
        .frame(maxWidth: .infinity)
        .padding(20)
    }
}
