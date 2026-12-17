import EnzignCore
import SwiftUI

struct ProfilePicker: View {
    @Environment(AppModel.self) private var app
    var lost: LostConnection? = nil
    var onSelect: () -> Void = {}
    @State private var adding = false
    @State private var removing: SavedPairing?
    @State private var error: String?

    var body: some View {
        List {
            if let lost {
                Text(lost.message).foregroundStyle(.secondary)
            }
            if let error = error ?? app.pairingError {
                Text(error).foregroundStyle(Theme.error)
            }
            if app.session == nil {
                if app.spotify != nil {
                    NavigationLink { SpotifyView() } label: { Label("Spotify", systemImage: "music.note") }
                }
                if app.appleMusic != nil {
                    NavigationLink { AppleMusicView() } label: { Label("Apple Music", systemImage: "music.quarternote.3") }
                }
                NavigationLink { ReaderShelfView() } label: { Label("Read on this device", systemImage: "book") }
            }
            ForEach(app.pairing.entries) { entry in
                Button {
                    Task { await select(entry) }
                } label: {
                    ProfilePickerRow(
                        name: entry.displayName ?? "Profile",
                        admin: entry.role == .admin,
                        server: showServer ? entry.serverLabel : nil,
                        trailingIcon: isCurrent(entry) ? "checkmark" : nil,
                        trailingLabel: "Current profile"
                    )
                }
                .foregroundStyle(.primary)
                .contextMenu {
                    Button("Remove from this device", systemImage: "trash", role: .destructive) { removing = entry }
                        .disabled(app.pairing.busy)
                }
                .swipeActions(allowsFullSwipe: false) {
                    Button("Remove", systemImage: "trash", role: .destructive) { removing = entry }
                        .disabled(app.pairing.busy)
                }
            }
            Button {
                error = nil
                app.clearPairingError()
                if app.pairing.entries.count < PairingModel.limit { adding = true }
                else { error = AppModel.message(for: .limit) }
            } label: {
                Label("Add profile", systemImage: "plus")
            }
        }
        .disabled(app.pairing.busy)
        .navigationTitle("Profiles")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $adding) {
            NavigationStack {
                PairingView(lost: nil, adding: true) {
                    adding = false
                    onSelect()
                }
                .navigationTitle("Add profile")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { adding = false }.disabled(app.pairing.busy)
                    }
                }
            }
            .interactiveDismissDisabled(app.pairing.busy)
        }
        .confirmationDialog(
            "Remove this profile from this device?",
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            presenting: removing
        ) { entry in
            Button("Remove", role: .destructive) {
                do {
                    try app.pairing.remove(entry.id)
                    app.sync()
                } catch let failure as PairingFailure {
                    self.error = AppModel.message(for: failure)
                } catch {
                    self.error = AppModel.message(for: .storage)
                }
            }
        } message: { entry in
            Text(entry.displayName ?? "Profile")
        }
    }

    private var showServer: Bool { Set(app.pairing.entries.map(\.serverLabel)).count > 1 }

    private func isCurrent(_ entry: SavedPairing) -> Bool {
        guard app.pairing.activeID == entry.id else { return false }
        if case .unpaired = app.pairing.state { return false }
        return true
    }

    private func select(_ entry: SavedPairing) async {
        error = nil
        app.clearPairingError()
        do {
            try await app.pairing.switchTo(entry.id)
            app.sync()
            onSelect()
        } catch {
            if error != .cancelled { self.error = AppModel.message(for: error) }
        }
    }
}

struct ProfilePickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppModel.self) private var app

    var body: some View {
        NavigationStack {
            ProfilePicker { dismiss() }
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Done") { dismiss() }.disabled(app.pairing.busy)
                    }
                }
        }
        .interactiveDismissDisabled(app.pairing.busy)
    }
}

struct ProfilePickerRow: View {
    let name: String
    let admin: Bool
    var server: String? = nil
    var trailingIcon: String? = nil
    var trailingLabel = ""

    var body: some View {
        HStack {
            Image(systemName: "person.crop.circle").accessibilityHidden(true)
            VStack(alignment: .leading) {
                Text(name)
                if let server { Text(server).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if admin {
                Image(systemName: "shield").accessibilityLabel("Admin")
            }
            if let trailingIcon {
                Image(systemName: trailingIcon).foregroundStyle(Theme.gold).accessibilityLabel(Text(trailingLabel))
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}
