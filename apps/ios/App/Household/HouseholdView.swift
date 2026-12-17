import EnzignCore
import SwiftUI

struct HouseholdView: View {
    @Environment(AppModel.self) private var app
    @Environment(LibrarySession.self) private var session
    @State private var creating = false
    @State private var failed = false

    private var household: HouseholdModel { session.household }
    private var profiles: [HouseholdProfile] {
        household.profiles.sorted { $0.displayName.localizedStandardCompare($1.displayName) == .orderedAscending }
    }

    var body: some View {
        if app.pairing.identity?.profile.role == .admin {
            List {
                if failed {
                    RetryRow(message: "Couldn’t load Household.") { Task { await reload() } }
                }
                ForEach(profiles, id: \.id) { profile in
                    let devices = household.devices(for: profile.id)
                    NavigationLink {
                        HouseholdProfileView(profileID: profile.id, household: household)
                    } label: {
                        HStack {
                            Label(profile.displayName, systemImage: "person.crop.circle")
                            Spacer()
                            if profile.role == .admin { Image(systemName: "shield").accessibilityLabel("Admin") }
                            if devices.contains(where: { $0.status == .pending }) {
                                Image(systemName: "clock").accessibilityLabel("Waiting for approval")
                            }
                            Label(devices.count.formatted(), systemImage: "iphone")
                                .foregroundStyle(.secondary)
                                .accessibilityLabel("\(devices.count) devices")
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
            }
            .navigationTitle("Household")
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button("New profile", systemImage: "plus") { creating = true }.labelStyle(.iconOnly)
                }
            }
            .task { await reload() }
            .refreshable { await reload() }
            .sheet(isPresented: $creating) {
                NavigationStack { NewHouseholdProfileView(household: household) }
            }
        }
    }

    private func reload() async {
        do {
            async let profiles: Void = household.refreshProfiles()
            async let devices = household.refreshDevices()
            _ = try await (profiles, devices)
            failed = false
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }
}
