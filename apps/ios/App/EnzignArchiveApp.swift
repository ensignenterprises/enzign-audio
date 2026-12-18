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
        }
    }
}

/** Shows pairing, approval or the library, depending on the pairing state. */
struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var invite: URL?
    @State private var confirmInvite = false
    @State private var inviteFailed = false
    @State private var readingPlayer = false

    var body: some View {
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
            if !app.readerPageVisible, let book = app.narrator.session?.document?.book {
                HStack {
                    Button { readingPlayer = true } label: {
                        Label(book.title, systemImage: "book").lineLimit(1)
                    }
                    Spacer()
                    Button(app.narrator.isPlaying ? "Pause reading" : "Resume reading",
                           systemImage: app.narrator.isPlaying ? "pause.fill" : "play.fill") { app.narrator.toggle() }
                        .labelStyle(.iconOnly)
                }.padding(.horizontal, 16).padding(.vertical, 10).background(Theme.background)
            }
        }
        .sheet(isPresented: $readingPlayer) {
            if let session = app.narrator.session, let source = session.origin, let model = session.shelf {
                NavigationStack {
                    ReaderPageView(model: model, source: source, session: session, dismissPlayer: { readingPlayer = false })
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
