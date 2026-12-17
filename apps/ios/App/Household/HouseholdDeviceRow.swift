import EnzignCore
import SwiftUI

struct HouseholdDeviceRow: View {
    let device: HouseholdDevice
    let household: HouseholdModel
    var onHandled: () -> Void = {}
    @State private var revoking = false
    @State private var busy = false
    @State private var error: String?

    private var pending: Bool { device.status == .pending }

    var body: some View {
        HStack {
            Image(systemName: pending ? "clock" : "iphone")
                .accessibilityLabel(pending ? "Waiting for approval" : "Device")
            VStack(alignment: .leading) {
                Text(device.name)
                if pending, let fingerprint = device.fingerprint {
                    Text(fingerprint).font(.caption.monospaced()).textSelection(.enabled)
                        .accessibilityLabel("Fingerprint \(fingerprint)")
                } else {
                    Text(device.pairedAt, style: .date).font(.caption).foregroundStyle(.secondary)
                }
                if let error { Text(error).font(.caption).foregroundStyle(Theme.error) }
            }
            Spacer()
            if pending {
                Button("Approve", systemImage: "checkmark") { Task { await update(approving: true) } }
                Button("Dismiss", systemImage: "xmark", role: .destructive) { Task { await update(approving: false) } }
            } else {
                Button("Revoke", systemImage: "xmark", role: .destructive) { revoking = true }
            }
        }
        .labelStyle(.iconOnly)
        .buttonStyle(.borderless)
        .disabled(busy)
        .confirmationDialog("Revoke \(device.name)?", isPresented: $revoking, titleVisibility: .visible) {
            Button("Revoke", role: .destructive) { Task { await update(approving: false) } }
        }
    }

    private func update(approving: Bool) async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            if approving { try await household.approveDevice(device.id) }
            else { try await household.revokeDevice(device.id) }
            onHandled()
        } catch {
            self.error = HouseholdModel.message(for: error, fallback: "Couldn’t update this device.")
        }
    }
}
