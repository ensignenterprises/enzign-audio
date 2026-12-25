import EnzignCore
import SwiftUI

/** The empty library inside this app: one thing to do. */
struct OnDeviceStart: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        VStack(spacing: 16) {
            Text("Add your music and audiobooks").font(Theme.serif(26)).foregroundStyle(Theme.ivory)
            Text("They play from this device, with no server and no internet.").foregroundStyle(Theme.muted)
            NavigationLink(value: LibraryRoute.uploads) {
                Label("Add music", systemImage: "plus").frame(minWidth: 180)
            }
            .buttonStyle(.borderedProminent)
            .foregroundStyle(Theme.background)
            if session.uploads.counts.busy {
                Text(session.uploads.counts.summary(onDevice: true)).foregroundStyle(Theme.muted)
            }
            ImportSteps().padding(.top, 16)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.vertical, 48)
    }
}
