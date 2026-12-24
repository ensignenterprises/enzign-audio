import EnzignCore
import SwiftUI

/** Keeps a collection on this device, shows how far that is, and removes it again. */
struct DownloadButton: View {
    let downloads: Downloads
    let kind: SavedKind
    let itemId: String
    @State private var asking = false
    @State private var failed = false
    @State private var removing = false

    private var id: String { SavedCollection.id(kind, itemId) }

    var body: some View {
        let progress = downloads.library.progress(id)
        Button {
            if progress == nil { add() } else { removing = true }
        } label: {
            Label(progress?.label ?? "Download", systemImage: progress?.finished == true ? "checkmark.circle" : "arrow.down.circle")
        }
        .buttonStyle(.borderless)
        .disabled(asking)
        .alert("Couldn’t start the download", isPresented: $failed) {
            Button("OK") {}
        } message: {
            Text("Check your connection and free space.")
        }
        .removeDownload(isPresented: $removing, unfinished: progress?.finished == false) { await downloads.remove(id) }
    }

    private func add() {
        asking = true
        Task {
            failed = !(await downloads.add(kind, itemId))
            asking = false
        }
    }
}

extension View {
    func removeDownload(isPresented: Binding<Bool>, unfinished: Bool, remove: @escaping () async -> Void) -> some View {
        confirmationDialog(
            unfinished ? "Stop this download?" : "Remove this download?", isPresented: isPresented, titleVisibility: .visible
        ) {
            Button("Remove", role: .destructive) { Task { await remove() } }
            Button("Keep", role: .cancel) {}
        } message: {
            Text("Its files are deleted from this device. Everything stays on your server.")
        }
    }
}
