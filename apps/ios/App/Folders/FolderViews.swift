import EnzignAPI
import EnzignCore
import SwiftUI

/** An admin's library folders, by kind, with add, remove and rescan. */
struct LibraryFoldersView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        List { FolderSections() }
            .scrollContentBackground(.hidden)
            .navigationTitle("Library folders")
            .refreshable { await session.folders.refresh() }
            .toolbar {
                Button("Rescan") { Task { await session.folders.rescan() } }
                    .disabled(session.folders.busy)
            }
    }
}

/** First-run setup: shown once to an admin while the server has no folders. */
struct LibrarySetupView: View {
    @Environment(LibrarySession.self) private var session

    var body: some View {
        NavigationStack {
            List {
                Text("Choose the folders on your server that hold your music and your audiobooks or stories.")
                    .foregroundStyle(Theme.muted)
                    .listRowBackground(Theme.background)
                FolderSections()
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .navigationTitle("Set up your library")
            .toolbar {
                Button(session.folders.access.roots.isEmpty ? "Skip" : "Done") { session.finishSetup() }
            }
        }
    }
}

/** One section per kind of folder, and the outcome of the last change. */
private struct FolderSections: View {
    @Environment(LibrarySession.self) private var session
    @State private var picking: LibraryKind?

    var body: some View {
        let folders = session.folders
        Group {
            switch folders.access {
            case .loading:
                ProgressView().frame(maxWidth: .infinity)
            case .unavailable:
                RetryRow(message: "Couldn’t load the library folders.") { Task { await folders.refresh() } }
            case .notOwner:
                Text("Only the server’s admin can change library folders.").foregroundStyle(Theme.muted)
            case .owner:
                section("Music", kind: .music)
                section("Audiobooks and stories", kind: .spoken)
                if let notice = folders.notice {
                    Text(Self.message(notice)).foregroundStyle(notice == .scanStarted ? Theme.muted : Theme.error)
                }
                if folders.busy { ProgressView().frame(maxWidth: .infinity) }
            }
        }
        .listRowBackground(Theme.background)
        .sheet(item: $picking) { kind in
            FolderPickerView(kind: kind) { path in
                picking = nil
                Task { await folders.add(path, kind: kind) }
            }
        }
    }

    private func section(_ title: String, kind: LibraryKind) -> some View {
        Section(title) {
            ForEach(session.folders.access.roots.filter { $0.kind == kind }, id: \.id) { root in
                HStack {
                    VStack(alignment: .leading) {
                        Text(root.path).foregroundStyle(Theme.ivory).lineLimit(2).truncationMode(.head)
                        if !root.available { Text("The server can’t read this folder.").font(.caption).foregroundStyle(Theme.error) }
                        if root.managed { Text("Set in the server’s settings").font(.caption).foregroundStyle(Theme.muted) }
                    }
                    Spacer()
                    if !root.managed {
                        Button(role: .destructive) { Task { await session.folders.remove(root) } } label: {
                            Image(systemName: "minus.circle").accessibilityLabel("Remove folder")
                        }
                        .buttonStyle(.borderless)
                        .disabled(session.folders.busy)
                    }
                }
                .listRowBackground(Theme.background)
            }
            Button { picking = kind } label: { Label("Add folder", systemImage: "plus") }
                .disabled(session.folders.busy)
                .listRowBackground(Theme.background)
        }
    }

    static func message(_ notice: FolderNotice) -> String {
        switch notice {
        case .scanStarted: "Scanning. New albums and books appear when the scan finishes."
        case .savedScanNotStarted: "The folder was saved, but the scan didn’t start. Tap Rescan."
        case .failed: "Couldn’t change the folders. Try again."
        case let .server(detail): detail
        }
    }
}

extension LibraryKind: @retroactive Identifiable {
    public var id: String { rawValue }
}

/** Browses folders on the server, starting from its starting places. */
private struct FolderPickerView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(\.dismiss) private var dismiss
    let kind: LibraryKind
    let choose: (String) -> Void
    @State private var path: String?
    @State private var list: ServerFolderList?
    @State private var failed: String?

    var body: some View {
        NavigationStack {
            List {
                if let current = list?.path {
                    Section {
                        Text(current).font(.caption).foregroundStyle(Theme.muted)
                        Button { choose(current) } label: { Label("Use this folder", systemImage: "checkmark.circle") }
                    }
                }
                if let failed { Text(failed).foregroundStyle(Theme.error) }
                if list?.path != nil {
                    Button { open(list?.parent) } label: { Label("Up", systemImage: "arrow.up") }
                }
                ForEach(list?.folders ?? [], id: \.path) { folder in
                    Button { open(folder.path) } label: { Label(folder.name, systemImage: "folder") }
                }
                if list?.truncated == true {
                    Text("Some folders aren’t shown.").font(.caption).foregroundStyle(Theme.muted)
                }
            }
            .navigationTitle(kind == .music ? "Music folder" : "Audiobooks folder")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .task(id: path) { await load() }
        }
    }

    private func open(_ next: String?) {
        path = next
    }

    private func load() async {
        do {
            list = try await session.folders.browse(path)
            failed = nil
        } catch {
            failed = error.serverStatusError?.detail ?? "Couldn’t open this folder."
        }
    }
}
