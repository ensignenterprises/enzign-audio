import EnzignAPI
import EnzignCore
import Foundation
import SwiftUI

struct InviteView: View {
    let profile: HouseholdProfile
    let household: HouseholdModel
    @Environment(\.dismiss) private var dismiss
    @State private var options = InviteOptions()
    @State private var issuedOptions: InviteOptions?
    @State private var invite: Components.Schemas.Pairing?
    @State private var baseline: Set<String>?
    @State private var awayAvailable = true
    @State private var busy = false
    @State private var error: String?
    @State private var deviceRefreshFailed = false
    @State private var redeemed = false

    private var arrivals: [HouseholdDevice] {
        baseline.map { household.arrivals(for: profile.id, after: $0) } ?? []
    }

    var body: some View {
        List {
            if arrivals.isEmpty {
                inviteControls
                if deviceRefreshFailed {
                    Text("Couldn’t check for new devices.").foregroundStyle(.secondary)
                }
            } else {
                Section {
                    ForEach(arrivals, id: \.id) { device in
                        if device.status == .pending {
                            HouseholdDeviceRow(device: device, household: household) { dismiss() }
                        } else {
                            Label(device.name, systemImage: "checkmark.circle")
                                .accessibilityValue("Paired")
                        }
                    }
                }
            }
        }
        .navigationTitle(profile.displayName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Close", systemImage: "xmark") { dismiss() }
                    .labelStyle(.iconOnly)
                    .disabled(busy)
            }
        }
        .interactiveDismissDisabled(busy)
        .task {
            if invite == nil { await newCode() }
            await pollDevices()
        }
        .onChange(of: arrivals.map(\.id)) {
            if !arrivals.isEmpty { redeemed = true }
        }
    }

    private var inviteControls: some View {
        Section {
            if awayAvailable {
                Picker("Where", selection: $options.homeOnly) {
                    Image(systemName: "house").accessibilityLabel("Home Wi-Fi only").tag(true)
                    Image(systemName: "globe").accessibilityLabel("Home and away").tag(false)
                }
                .pickerStyle(.segmented)
                .disabled(busy)
            } else {
                Label("Home Wi-Fi only", systemImage: "house")
            }
            if awayAvailable, !options.homeOnly {
                Picker("Valid for", selection: $options.validity) {
                    Text("5m").accessibilityLabel("5 minutes").tag(InviteValidity.fiveMinutes)
                    Text("1h").accessibilityLabel("1 hour").tag(InviteValidity.oneHour)
                    Text("1d").accessibilityLabel("1 day").tag(InviteValidity.oneDay)
                }
                .pickerStyle(.segmented)
                .disabled(busy)
            }

            TimelineView(.periodic(from: .now, by: 1)) { timeline in
                let matching = !redeemed && options == issuedOptions ? invite : nil
                let remaining = matching.map { InviteOptions.secondsRemaining(until: $0.expiresAt, now: timeline.date) }
                VStack(spacing: 16) {
                    if busy { ProgressView() }
                    else if let matching, let remaining, remaining > 0 {
                        InviteQRCode(link: matching.link).equatable()
                    }
                    HStack(spacing: 20) {
                        if let matching, let remaining, remaining > 0 {
                            Label(countdown(remaining), systemImage: "clock")
                                .monospacedDigit()
                                .accessibilityLabel("Time remaining")
                                .accessibilityValue(countdown(remaining))
                            if let link = URL(string: matching.link) {
                                ShareLink(item: link) { Label("Share invite", systemImage: "square.and.arrow.up") }
                                    .labelStyle(.iconOnly)
                            }
                        } else if redeemed {
                            Text("Code used").foregroundStyle(.secondary)
                        } else if remaining == 0 {
                            Text("Expired").foregroundStyle(.secondary)
                        }
                        Button("New code", systemImage: "arrow.clockwise") { Task { await newCode() } }
                            .labelStyle(.iconOnly)
                            .disabled(busy)
                    }
                    .buttonStyle(.borderless)
                    if let error { Text(error).foregroundStyle(Theme.error) }
                }
                .frame(maxWidth: .infinity)
            }
        }
    }

    private func newCode() async {
        guard !busy, !Task.isCancelled else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            // The API does not identify which code a device redeemed. Take a
            // snapshot before issuing this code to identify arrivals for this profile.
            let known = try await household.refreshDevices()
            try Task.checkCancellation()
            let request = options
            let made = try await household.createInvite(for: profile.displayName, options: request)
            try Task.checkCancellation()
            if made.homeOnly == true, !request.homeOnly {
                // Servers with remote access disabled return a home-only code.
                awayAvailable = false
                options.homeOnly = true
            }
            issuedOptions = options
            baseline = Set(known.map(\.id))
            redeemed = false
            invite = made
        } catch {
            if !Task.isCancelled {
                self.error = HouseholdModel.message(for: error, fallback: "Couldn’t create an invite.")
            }
        }
    }

    private func pollDevices() async {
        while !Task.isCancelled {
            do {
                try await Task.sleep(for: .seconds(3))
                try await household.refreshDevices()
                deviceRefreshFailed = false
            } catch {
                if Task.isCancelled { return }
                deviceRefreshFailed = true
            }
        }
    }

    private func countdown(_ seconds: Int) -> String {
        let clock = String(format: "%02d:%02d", (seconds / 60) % 60, seconds % 60)
        return seconds >= 3600 ? "\(seconds / 3600):\(clock)" : clock
    }
}
