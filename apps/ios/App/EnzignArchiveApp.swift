import EnzignCore
import SwiftUI

@main
struct EnzignArchiveApp: App {
    @State private var app = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .environment(app.playback)
                .preferredColorScheme(.dark)
                .tint(Theme.gold)
                .onOpenURL { app.open($0) }
        }
    }
}

/** Shows pairing, approval or the library, depending on the pairing state. */
struct RootView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Group {
            switch app.pairing.state {
            case .restoring:
                Panel(busy: true) { EmptyView() }
            case let .unpaired(reason):
                PairingView(lost: reason)
            case let .awaitingApproval(_, fingerprint):
                ApprovalView(fingerprint: fingerprint)
            case .connected:
                if let session = app.session {
                    LibraryView()
                        .environment(session)
                        .id(ObjectIdentifier(session))
                } else {
                    Panel(busy: true) { EmptyView() }
                }
            }
        }
        .background(Theme.background.ignoresSafeArea())
        .onChange(of: app.pairing.connection.map(ObjectIdentifier.init)) { app.sync() }
        .onAppear { app.sync() }
    }
}
