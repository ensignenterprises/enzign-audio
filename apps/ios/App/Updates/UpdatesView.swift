import EnzignCore
import SwiftUI

/** The versions of the server and this app, and how to update each. */
struct UpdatesView: View {
    /** Where the install guide explains how to turn updates on. */
    static let guide = URL(string: "https://github.com/ensignenterprises/enzign-audio/blob/main/deploy/README.md#update")!

    @Environment(LibrarySession.self) private var session

    var body: some View {
        List {
            if session.folders.access.isOwner, !session.connection.onDevice { ServerUpdateSection(updates: session.updates) }
            Section("This app") {
                LabeledContent("Version", value: AppRelease.version)
                if let testFlight = AppRelease.testFlight {
                    Link(destination: testFlight) { Label("Update in TestFlight", systemImage: "arrow.up.forward.app") }
                } else {
                    Text("The App Store keeps this app up to date.").foregroundStyle(Theme.muted)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle("Updates")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct ServerUpdateSection: View {
    let updates: ServerUpdates

    var body: some View {
        Section("Server") {
            if let version = updates.update?.currentVersion { LabeledContent("Version", value: version) }
            HStack(spacing: 12) {
                Text(updates.headline)
                if updates.busy {
                    Spacer()
                    ProgressView()
                }
            }
            if let setback = updates.setback { Text(setback).foregroundStyle(Theme.error) }
            if !updates.supported || updates.update?.state == .off {
                Link("How to turn it on", destination: UpdatesView.guide)
            } else if updates.offer != nil {
                Button("Update the server") { Task { await updates.install() } }.bold()
                Text("The server backs itself up first and is away for a minute or two.")
                    .font(.caption)
                    .foregroundStyle(Theme.muted)
            } else if !updates.installing {
                Button("Check for updates") { Task { await updates.check() } }.disabled(updates.busy)
            }
        }
    }
}

/**
 * Offers a server update on the home page, or says that one is running. A
 * version that didn't work isn't offered here again, only on the Updates page.
 */
struct UpdateNotice: View {
    let updates: ServerUpdates

    var body: some View {
        if updates.installing || (updates.offer != nil && !updates.offerFailed) {
            HStack(spacing: 12) {
                Text(updates.installing ? updates.headline : "A new server version is ready.")
                    .foregroundStyle(Theme.ivory)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if updates.installing {
                    NavigationLink("Details", value: LibraryRoute.updates).foregroundStyle(Theme.gold)
                } else {
                    Button("Update") { Task { await updates.install() } }.buttonStyle(.borderedProminent)
                }
            }
            .padding(16)
            .background(Theme.surfaceVariant, in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
        }
    }
}
