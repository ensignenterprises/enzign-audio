import AVFoundation
import EnzignCore
import SwiftUI

/** Pairs this device by scanning the server's QR code or pasting an invite link. */
struct PairingView: View {
    @Environment(AppModel.self) private var app
    let lost: LostConnection?
    var adding = false
    var onPaired: () -> Void = {}
    @State private var scanning = false
    @State private var reader = false
    @State private var cameraDenied = false
    @State private var streaming: StreamingPage?
    @State private var storageError: String?

    var body: some View {
        Panel(message: message, busy: app.pairing.busy) {
            VStack(spacing: 14) {
                Button {
                    app.clearPairingError()
                    Task { await openScanner() }
                } label: {
                    Label("Scan QR code", systemImage: "qrcode.viewfinder")
                        .frame(minWidth: 220)
                }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.background)

                // A friend away from home receives the invite as a link they can't scan.
                PasteButton(payloadType: String.self) { strings in
                    guard let text = strings.first?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return }
                    Task { await pair(text) }
                }
                .labelStyle(.titleAndIcon)
                .tint(Theme.surfaceVariant)

                if !adding, app.pairing.playsOnDevice {
                    Button("Play music on this device", systemImage: "music.note") {
                        Task { await app.openOnDevice() }
                    }
                    .buttonStyle(.bordered)
                }

                if !adding {
                    Button("Read on this device", systemImage: "book") { reader = true }
                }

                // Streaming accounts work without a server (ADR 0017).
                if !adding, app.spotify != nil {
                    Button("Your Spotify library") { streaming = .spotify }.foregroundStyle(Theme.gold)
                }
                if !adding, app.appleMusic != nil {
                    Button("Your Apple Music library") { streaming = .appleMusic }.foregroundStyle(Theme.gold)
                }

                if case .storage = lost {
                    Button("Forget the unreadable pairing") {
                        do { try app.pairing.forgetUnreadable() }
                        catch let failure as PairingFailure { storageError = AppModel.message(for: failure) }
                        catch { storageError = AppModel.message(for: .storage) }
                    }
                    .foregroundStyle(Theme.muted)
                }
            }
        }
        .sheet(isPresented: $reader) {
            NavigationStack {
                ReaderShelfView()
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { reader = false } } }
            }
        }
        .sheet(item: $streaming) { page in
            StreamingSheet(page: page)
        }
        .sheet(isPresented: $scanning) {
            QRScannerSheet { code in
                scanning = false
                Task { await pair(code) }
            }
        }
    }

    private var message: String {
        if cameraDenied { return "Allow camera access in Settings to scan the code, or paste an invite link." }
        if let error = app.pairingError { return error }
        return storageError ?? lost?.message ?? "Scan a pairing QR code or paste an invite link."
    }

    private func pair(_ text: String) async {
        if await app.pair(text) { onPaired() }
    }

    private func openScanner() async {
        cameraDenied = false
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            scanning = true
        case .notDetermined:
            if await AVCaptureDevice.requestAccess(for: .video) { scanning = true } else { cameraDenied = true }
        default:
            cameraDenied = true
        }
    }
}

/** Shown while the server's admin has not approved this device (ADR 0015). */
struct ApprovalView: View {
    @Environment(AppModel.self) private var app
    let fingerprint: String
    @State private var picking = false

    var body: some View {
        Panel(message: "Ask your server’s admin to approve this device. Check that they see the same code:") {
            VStack(spacing: 20) {
                Text(fingerprint)
                    .font(.system(.title, design: .monospaced))
                    .foregroundStyle(Theme.ivory)
                    .textSelection(.enabled)
                ProgressView().tint(Theme.ivory)
                Button("Profiles", systemImage: "person.2") { picking = true }
                    .foregroundStyle(Theme.muted)
            }
        }
        .sheet(isPresented: $picking) { ProfilePickerSheet() }
    }
}

extension LostConnection {
    var message: String {
        switch self {
        case .revoked: "The server removed this pairing."
        case .storage: "The saved pairing couldn’t be read."
        case .notApproved: "Approval expired. Ask for a new invite."
        case .onDevice: "Couldn’t open the library on this device. Try again."
        }
    }
}

/** A streaming service's page, opened before any server is paired. */
enum StreamingPage: String, Identifiable {
    case spotify
    case appleMusic

    var id: String { rawValue }
}

private struct StreamingSheet: View {
    let page: StreamingPage
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                switch page {
                case .spotify: SpotifyView()
                case .appleMusic: AppleMusicView()
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("Done") { dismiss() } }
            }
        }
        .preferredColorScheme(.dark)
    }
}
