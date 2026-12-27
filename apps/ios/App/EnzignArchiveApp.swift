import EnzignCore
import SwiftUI

@main
struct EnzignArchiveApp: App {
    @State private var app = AppModel()

    init() { KokoroResources.custom.discardLeftovers() }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .environment(app.playback)
                .preferredColorScheme(.dark)
                .tint(Theme.gold)
        }
    }
}

/** Shows pairing, approval or the library, depending on the pairing state. */
struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    /** Lets a short import finish after the app is left. */
    @State private var addingTime = BackgroundTime("Add music")
    @State private var invite: URL?
    @State private var confirmInvite = false
    @State private var inviteFailed = false

    var body: some View {
        @Bindable var app = app
        Group {
            switch app.pairing.state {
            case .restoring:
                Panel(busy: true) { EmptyView() }
            case let .unpaired(reason):
                if app.pairing.entries.isEmpty {
                    PairingView(lost: reason)
                } else {
                    NavigationStack { ProfilePicker(lost: reason) }
                }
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
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if PlaybackBarPlacement.current(paired: app.session != nil) == .standalone, app.barSource == .reader {
                PlaybackBar().background(Theme.background)
            }
        }
        .sheet(isPresented: $app.showReadingPlayer) {
            if let session = app.narrator.session, let source = session.origin, let model = session.shelf {
                NavigationStack {
                    ReaderPageView(model: model, source: source, session: session, dismissPlayer: { app.showReadingPlayer = false })
                }
            }
        }
        .background(Theme.background.ignoresSafeArea())
        .onChange(of: app.pairing.connection.map(ObjectIdentifier.init)) { app.sync() }
        .onAppear { app.sync() }
        .onChange(of: scenePhase) {
            if scenePhase == .background {
                app.spotify?.remote.background()
                app.narrator.session?.save()
                addingTime.keep(app.session?.uploads.counts.busy == true)
            }
            if scenePhase == .active { addingTime.keep(false) }
            if scenePhase == .active { app.pairing.resumeOnDevice() }
            if scenePhase == .active, let session = app.session { 
                Task {
                    await session.checkServer()
                    await session.refreshListening()
                }
            }
            if scenePhase == .active, app.pairing.identity == nil { app.pairing.refreshIdentity() }
        }
        .onOpenURL { url in
            guard url.scheme == "enzign-audio", url.host == "pair" else { return }
            if app.pairing.entries.isEmpty {
                Task { await app.pair(url.absoluteString) }
            } else {
                invite = url
                confirmInvite = true
            }
        }
        .alert("Add profile?", isPresented: $confirmInvite, presenting: invite) { url in
            Button("Add profile") {
                invite = nil
                Task { inviteFailed = !(await app.pair(url.absoluteString)) }
            }
            Button("Cancel", role: .cancel) { invite = nil }
        }
        .alert("Couldn’t add profile", isPresented: $inviteFailed) {
            Button("OK") { app.clearPairingError() }
        } message: {
            if let error = app.pairingError { Text(error) }
        }
    }
}
