import EnzignAPI
import EnzignCore
import Foundation
import Observation

/** Where a file is in its upload. */
enum UploadState: Equatable {
    case waiting
    case sending(Int64)
    /** Stored in the library folder. */
    case done
    /** The folder doesn't take this type of file, or the file is empty or too large. */
    case refused
    /** With the server's explanation, when it gave one. */
    case failed(String?)

    var finished: Bool {
        switch self {
        case .waiting, .sending: false
        case .done, .refused, .failed: true
        }
    }
}

struct UploadItem: Identifiable {
    let id = UUID()
    let source: UploadSource
    let request: UploadRequest
    var state: UploadState
}

/** Holds the upload policy and sends picked files one at a time. */
@MainActor
@Observable
final class UploadsModel {
    private(set) var policy: UploadPolicy?
    private(set) var failed = false
    private(set) var items: [UploadItem] = []
    /** Increases after a scan finds added audio, so shelves know to reload. */
    private(set) var changes = 0
    let onDevice: Bool
    private let client: Client
    @ObservationIgnored private var sender: Task<Void, Never>?
    @ObservationIgnored private var watcher: Task<Void, Never>?
    @ObservationIgnored private var scanID: String?

    init(client: Client, onDevice: Bool) {
        self.client = client
        self.onDevice = onDevice
    }

    var allowed: Bool { policy?.allowed == true }

    func refresh() async {
        do {
            policy = try await client.getUploadPolicy().ok.body.json
            failed = false
        } catch {
            failed = policy == nil
        }
    }

    /** Queues files for [folder]. Files of a type it doesn't take fail at once. */
    func add(_ files: [UploadSource], to folder: UploadFolder) {
        guard let policy else { return }
        let base = onDevice ? UploadNames.deviceFolder : UploadNames.serverFolder
        let target = UploadNames.folder(kind: folder.kind, names: files.map(\.name), base: base)
        for file in files {
            let name = UploadNames.safe(file.name)
            let taken = name.map { folder.extensions.contains(UploadNames.fileExtension($0)) } ?? false
            items.append(UploadItem(
                source: file,
                request: .init(rootId: folder.rootId, fileName: name ?? file.name, folder: target, size: file.size),
                state: taken && file.size > 0 && file.size <= policy.maxFileBytes ? .waiting : .refused
            ))
        }
        if sender == nil { sender = Task { await sendAll(chunkBytes: policy.chunkBytes) } }
    }

    func clearFinished() {
        items.removeAll { $0.state.finished }
    }

    /** Ends the queue when the library closes. */
    func stop() {
        sender?.cancel()
        watcher?.cancel()
    }

    private func sendAll(chunkBytes: Int) async {
        while !Task.isCancelled, let next = items.first(where: { $0.state == .waiting }) {
            set(next.id, .sending(0))
            do {
                let upload = try await ChunkSender(client: client).send(next.source, next.request, chunkBytes: chunkBytes) { sent in
                    await self.set(next.id, .sending(sent))
                }
                set(next.id, .done)
                scanID = upload.scanId
                watchScan()
            } catch {
                set(next.id, .failed(error.serverStatusError?.detail))
            }
        }
        sender = nil
    }

    private func set(_ id: UUID, _ state: UploadState) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        items[index].state = state
    }

    /** One watcher follows the latest scan, so adding many songs reloads the shelves only now and then. */
    private func watchScan() {
        guard watcher == nil else { return }
        watcher = Task {
            while !Task.isCancelled, let id = scanID {
                try? await Task.sleep(for: .seconds(2))
                let scan = try? await client.getLibraryScan(path: .init(scanId: id)).ok.body.json
                if scan?.state == .running { continue }
                if scanID == id { scanID = nil }
                changes += 1
            }
            watcher = nil
        }
    }
}
