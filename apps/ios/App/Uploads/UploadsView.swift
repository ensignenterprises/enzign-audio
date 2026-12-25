import EnzignCore
import SwiftUI
import UniformTypeIdentifiers

/** Adds music and audiobooks to the server, or to the library inside this app. */
struct UploadsView: View {
    @Environment(LibrarySession.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @State private var target: UploadFolder?
    @State private var picking = false
    @State private var pickingFolder = false
    @State private var reading = false
    @State private var notice: String?
    @State private var computer = ComputerFiles(root: .documentsDirectory)

    /** Longer queues list only what is left or failed. */
    private static let maxListedDone = 50

    private var uploads: UploadsModel { session.uploads }

    var body: some View {
        List {
            if let policy = uploads.policy, policy.allowed {
                if uploads.onDevice, !uploads.counts.busy, !computer.files.isEmpty { computerSection(policy) }
                Section {
                    ForEach(policy.folders, id: \.rootId) { folder in choices(folder) }
                } footer: {
                    Text(uploads.onDevice
                        ? "The app keeps its own copies, so they take up space, and deleting the app deletes them. Your originals stay where they are."
                        : "Choose files, or a whole folder with everything in it.")
                }
                if reading {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Looking through the folder…").foregroundStyle(Theme.muted)
                    }
                }
                if let notice { Text(notice).foregroundStyle(Theme.error) }
                if uploads.counts.total > 0 {
                    Section {
                        UploadProgress(uploads: uploads)
                        ForEach(listed) { UploadRow(item: $0, onDevice: uploads.onDevice) }
                    }
                } else if uploads.onDevice, computer.files.isEmpty {
                    Section { ImportSteps() }
                }
            } else if uploads.policy != nil {
                Text("Audio uploads are unavailable.").foregroundStyle(Theme.muted)
            } else if uploads.failed {
                RetryRow(message: "Couldn’t reach the library.") { Task { await load() } }
            } else {
                ProgressView().frame(maxWidth: .infinity)
            }
        }
        .scrollContentBackground(.hidden)
        .navigationTitle(uploads.onDevice ? "Add music" : "Upload audio")
        .task { await load() }
        .task(id: scenePhase) { await watchComputer() }
        .fileImporter(isPresented: $picking, allowedContentTypes: types, allowsMultipleSelection: true) { result in
            guard let target, case let .success(urls) = result, !urls.isEmpty else { return }
            Task { await add(urls, to: target) }
        }
        // Adding stops soon after the screen locks.
        .onChange(of: adding, initial: true) { UIApplication.shared.isIdleTimerDisabled = adding }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    private func load() async {
        // Does nothing when the library already opened well.
        await uploads.resume()
        await uploads.refresh()
    }

    private var adding: Bool { uploads.counts.busy && !uploads.noSpace }

    private var listed: [UploadItem] {
        guard uploads.counts.total > Self.maxListedDone else { return uploads.items }
        return uploads.items.filter { if case .done = $0.state { false } else { true } }
    }

    private func choices(_ folder: UploadFolder) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(folder.name).foregroundStyle(Theme.ivory)
            Text(hint(folder)).font(.caption).foregroundStyle(Theme.muted)
            HStack(spacing: 12) {
                Button("Choose files") { pick(folder, wholeFolder: false) }
                Button("Choose a folder") { pick(folder, wholeFolder: true) }
            }
            .buttonStyle(.bordered)
            .disabled(reading)
        }
        .padding(.vertical, 4)
    }

    private func computerSection(_ policy: UploadPolicy) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text(computer.files.count == 1 ? "1 file from your computer" : "\(computer.files.count) files from your computer")
                    .foregroundStyle(Theme.ivory)
                if computer.copying {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Still copying…").foregroundStyle(Theme.muted)
                    }
                } else {
                    HStack(spacing: 12) {
                        ForEach(policy.folders, id: \.rootId) { folder in
                            Button(folder.kind == .music ? "Add as music" : "Add as audiobooks") {
                                notice = nil
                                uploads.add(computer.take(), to: folder)
                            }
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(.vertical, 4)
        } footer: {
            Text("They move into your library, so they don’t take up space twice. The originals on your computer stay there.")
        }
    }

    private func pick(_ folder: UploadFolder, wholeFolder: Bool) {
        target = folder
        pickingFolder = wholeFolder
        notice = nil
        picking = true
    }

    private func add(_ urls: [URL], to folder: UploadFolder) async {
        guard pickingFolder else {
            let files = urls.compactMap(PickedFile.init)
            if files.isEmpty { notice = "The selected files couldn’t be read." } else { uploads.add(AudioPick(files: files), to: folder) }
            return
        }
        reading = true
        defer { reading = false }
        var added = false
        var inCloud = 0
        for url in urls {
            let pick = await Task.detached { PickedFile.folder(url) }.value
            if uploads.add(pick, to: folder) { added = true }
            inCloud += pick.inCloud.filter { folder.extensions.contains(UploadNames.fileExtension($0)) }.count
        }
        if inCloud > 0 {
            notice = "\(inCloud) of the files are still in iCloud. In the Files app, hold the folder and choose Download Now, "
                + "then add it again."
        } else if !added {
            notice = "There is no music in that folder that can be added."
        }
    }

    /** Looks for files from a computer while this page shows. */
    private func watchComputer() async {
        guard uploads.onDevice, scenePhase == .active else { return }
        while !Task.isCancelled {
            if !uploads.counts.busy, let extensions = uploads.policy?.folders.first?.extensions { await computer.refresh(extensions) }
            try? await Task.sleep(for: .seconds(2))
        }
    }

    private var types: [UTType] {
        if pickingFolder { return [.folder] }
        return [.audio] + (target?.extensions ?? []).compactMap { UTType(filenameExtension: String($0.dropFirst())) }
    }

    private func hint(_ folder: UploadFolder) -> String {
        switch (uploads.onDevice, folder.kind) {
        case (true, .music): "MP3, M4A, FLAC and more"
        case (false, .music): "Music"
        case (_, .spoken): "Files chosen together become one book. In a folder, each folder inside is a book."
        }
    }
}
