import EnzignCore
import SwiftUI

struct HouseholdProfileView: View {
    let profileID: String
    let household: HouseholdModel
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var inviting = false
    @State private var renaming = false
    @State private var deleting = false
    @State private var name = ""
    @State private var busy = false
    @State private var error: String?

    private var profile: HouseholdProfile? { household.profiles.first { $0.id == profileID } }

    var body: some View {
        if let profile {
            List {
                Button("Invite", systemImage: "qrcode") { inviting = true }
                if let error { Text(error).foregroundStyle(Theme.error) }

                Section("Devices") {
                    ForEach(orderedDevices, id: \.id) { device in
                        HouseholdDeviceRow(device: device, household: household)
                    }
                    if orderedDevices.isEmpty { Text("No devices").foregroundStyle(.secondary) }
                }
            }
            .disabled(busy)
            .navigationTitle(profile.displayName)
            .toolbar {
                ToolbarItemGroup(placement: .primaryAction) {
                    Button("Rename", systemImage: "pencil") {
                        name = profile.displayName
                        renaming = true
                    }
                    .labelStyle(.iconOnly)
                    Button("Delete profile", systemImage: "trash", role: .destructive) { deleting = true }
                        .labelStyle(.iconOnly)
                }
            }
            .task { await reloadDevices() }
            .refreshable { await reloadDevices() }
            .sheet(isPresented: $inviting) {
                NavigationStack { InviteView(profile: profile, household: household) }
            }
            .alert("Rename profile", isPresented: $renaming) {
                TextField("Name", text: $name)
                Button("Save") { Task { await rename() } }
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog("Delete \(profile.displayName)?", isPresented: $deleting, titleVisibility: .visible) {
                Button("Delete profile", role: .destructive) { Task { await delete() } }
            } message: {
                Text("This deletes the profile’s data and revokes its devices.")
            }
        }
    }

    private var orderedDevices: [HouseholdDevice] {
        household.devices(for: profileID).sorted { lhs, rhs in
            if (lhs.status == .pending) != (rhs.status == .pending) { return lhs.status == .pending }
            return lhs.pairedAt > rhs.pairedAt
        }
    }

    private func reloadDevices() async {
        do {
            try await household.refreshDevices()
        } catch {
            if !Task.isCancelled { self.error = "Couldn’t refresh devices." }
        }
    }

    private func rename() async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            try await household.renameProfile(profileID, name: name.trimmingCharacters(in: .whitespacesAndNewlines))
            if app.pairing.identity?.profile.id == profileID { app.pairing.refreshIdentity() }
        } catch {
            self.error = HouseholdModel.message(for: error, fallback: "Couldn’t rename this profile.")
        }
    }

    private func delete() async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            try await household.deleteProfile(profileID)
            dismiss()
        } catch {
            self.error = HouseholdModel.message(for: error, fallback: "Couldn’t delete this profile.")
        }
    }
}
