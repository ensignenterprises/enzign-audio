import EnzignCore
import SwiftUI
import UniformTypeIdentifiers

/** Adds music and audiobooks to the server, or to the library inside this app. */
struct UploadsView: View {
    @Environment(LibrarySession.self) private var session
    @State private var target: UploadFolder?
    @State private var picking = false
    @State private var unreadable = false

    private var uploads: UploadsModel { session.uploads }

    var body: some View {
        List {
            if let policy = uploads.policy, policy.allowed {
                Section {
                    ForEach(policy.folders, id: \.rootId) { folder in
                        Button {
                            target = folder
                            picking = true
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(folder.name).foregroundStyle(Theme.ivory)
                                    Text(hint(folder)).font(.caption).foregroundStyle(Theme.muted)
                                }
                                Spacer()
                                Label("Choose files", systemImage: "plus").labelStyle(.titleAndIcon)
                            }
                        }
                    }
                } footer: {
                    Text(uploads.onDevice
                        ? "The app keeps its own copies, so they take up space, and deleting the app deletes them. Your originals stay where they are."
                        : "Choose a library folder for your music or audiobooks.")
                }
                if unreadable { Text("The selected files couldn’t be read.").foregroundStyle(Theme.error) }
                if !uploads.items.isEmpty {
                    Section {
                        ForEach(uploads.items) { UploadRow(item: $0, onDevice: uploads.onDevice) }
                        if uploads.items.contains(where: \.state.finished) {
                            Button("Clear finished") { uploads.clearFinished() }
                        }
                    }
                }
            } else if uploads.policy != nil {
                Text("Audio uploads are unavailable.").foregroundStyle(Theme.muted)
            } else if uploads.failed {
                RetryRow(message: "Couldn’t reach the library.") { Task { await uploads.refresh() } }
            } else {
                ProgressView().frame(maxWidth: .infinity)
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle(uploads.onDevice ? "Add music" : "Upload audio")
        .task { await uploads.refresh() }
        .fileImporter(isPresented: $picking, allowedContentTypes: types, allowsMultipleSelection: true) { result in
            guard let target, case let .success(urls) = result, !urls.isEmpty else { return }
            // Parts of a book play in the order their names give.
            let files = urls.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
                .compactMap(PickedFile.init)
            unreadable = files.isEmpty
            uploads.add(files, to: target)
        }
    }

    private var types: [UTType] {
        [.audio] + (target?.extensions ?? []).compactMap { UTType(filenameExtension: String($0.dropFirst())) }
    }

    private func hint(_ folder: UploadFolder) -> String {
        switch (uploads.onDevice, folder.kind) {
        case (true, .music): "MP3, M4A, FLAC and more"
        case (true, .spoken): "Files chosen together become one book"
        case (false, .music): "Music"
        case (false, .spoken): "Audiobooks"
        }
    }
}

private struct UploadRow: View {
    let item: UploadItem
    let onDevice: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(item.source.name).lineLimit(1)
                Spacer()
                switch item.state {
                case .done:
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.gold)
                        .accessibilityLabel(onDevice ? "Added" : "Uploaded")
                case .refused, .failed:
                    Image(systemName: "exclamationmark.triangle").foregroundStyle(Theme.error)
                        .accessibilityLabel(onDevice ? "Not added" : "Upload failed")
                case .waiting, .sending: EmptyView()
                }
            }
            switch item.state {
            case .waiting: ProgressView(value: 0)
            case let .sending(sent): ProgressView(value: min(1, Double(sent) / Double(max(item.source.size, 1))))
            case .done: EmptyView()
            case .refused: Text("Unsupported file type or size.").font(.caption).foregroundStyle(Theme.error)
            case let .failed(detail):
                Text(detail ?? (onDevice ? "Couldn’t add this file." : "Upload failed."))
                    .font(.caption).foregroundStyle(Theme.error)
            }
        }
    }
}

/** The empty library inside this app: one thing to do. */
struct OnDeviceStart: View {
    var body: some View {
        VStack(spacing: 16) {
            Text("Add your music and audiobooks").font(Theme.serif(26)).foregroundStyle(Theme.ivory)
            Text("They play from this device, with no server and no internet.").foregroundStyle(Theme.muted)
            NavigationLink(value: LibraryRoute.uploads) {
                Label("Add music", systemImage: "plus").frame(minWidth: 180)
            }
            .buttonStyle(.borderedProminent)
            .foregroundStyle(Theme.background)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.vertical, 48)
    }
}
