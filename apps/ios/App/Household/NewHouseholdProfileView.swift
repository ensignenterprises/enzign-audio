import EnzignAPI
import EnzignCore
import SwiftUI

struct NewHouseholdProfileView: View {
    let household: HouseholdModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var role = Components.Schemas.ProfileRole.member
    @State private var created: HouseholdProfile?
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        if let created {
            InviteView(profile: created, household: household)
        } else {
            Form {
                TextField("Name", text: $name)
                Picker("Role", selection: $role) {
                    Image(systemName: "person").accessibilityLabel("Member").tag(Components.Schemas.ProfileRole.member)
                    Image(systemName: "shield").accessibilityLabel("Admin").tag(Components.Schemas.ProfileRole.admin)
                }
                .pickerStyle(.segmented)
                if let error { Text(error).foregroundStyle(Theme.error) }
                Button("Invite", systemImage: "qrcode") { Task { await create() } }
                    .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .disabled(busy)
            .navigationTitle("New profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) }
            }
            .interactiveDismissDisabled(busy)
        }
    }

    private func create() async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            created = try await household.createProfile(name: name.trimmingCharacters(in: .whitespacesAndNewlines), role: role)
        } catch {
            self.error = HouseholdModel.message(for: error, fallback: "Couldn’t create this profile.")
        }
    }
}
