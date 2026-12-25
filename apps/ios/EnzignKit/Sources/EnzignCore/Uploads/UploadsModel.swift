import EnzignAPI
import Foundation
import Observation

/** Holds the upload policy and sends picked files one at a time. */
@MainActor
@Observable
public final class UploadsModel {
    public private(set) var policy: UploadPolicy?
    public private(set) var failed = false
    public private(set) var items: [UploadItem] = []
    public private(set) var counts = UploadCounts()
    /** Adding waits because this device is nearly full. */
    public private(set) var noSpace = false
    /** Increases after a scan finds added audio, so shelves know to reload. */
    public private(set) var changes = 0
    public let onDevice: Bool
    private let client: Client
    @ObservationIgnored private let store: (any ImportStore)?
    @ObservationIgnored private var sender: Task<Void, Never>?
    @ObservationIgnored private var watcher: Task<Void, Never>?
    @ObservationIgnored private var saving: Task<Void, Never>?
    @ObservationIgnored private var scanID: String?
    @ObservationIgnored private var resuming = false
    /** Nothing may save a shorter list before the old one is read. */
    @ObservationIgnored private var resumed = false
    @ObservationIgnored private var closed = false

    /** The saved list is long, and what it names twice is not added twice. */
    private static let saveEvery = 50

    /** [store] is for the library inside this app. */
    public init(client: Client, onDevice: Bool, store: (any ImportStore)? = nil) {
        self.client = client
        self.onDevice = onDevice
        self.store = store
    }

    public var allowed: Bool { policy?.allowed == true }

    public func refresh() async {
        do {
            policy = try await client.getUploadPolicy().ok.body.json
            failed = false
        } catch {
            failed = policy == nil
        }
    }

    /** Goes on with what was left to add when the app closed. Safe to repeat. */
    public func resume() async {
        guard let store, !resuming else { return }
        resuming = true
        await refresh()
        guard let policy else {
            resuming = false
            return
        }
        let left = await Task.detached { store.read() }.value
        let roots = Set(policy.folders.map(\.rootId))
        items = left.filter { roots.contains($0.request.rootId) }.map { UploadItem(source: $0.source, request: $0.request) } + items
        resumed = true
        counts = UploadCounts(items)
        save()
        start()
    }

    /**
     * Queues what was picked for [folder]. Of a picked folder, that is only the
     * audio; files picked on their own that the library folder doesn't take fail
     * at once. Returns false when there is nothing to add.
     */
    @discardableResult
    public func add(_ pick: AudioPick, to folder: UploadFolder) -> Bool {
        guard let policy, !closed else { return false }
        let audio = pick.folder == nil ? pick : pick.audio(folder.extensions)
        let target = UploadNames.folders(
            kind: folder.kind, pick: audio, base: onDevice ? UploadNames.deviceFolder : UploadNames.serverFolder
        )
        items += audio.files.map { file in
            let name = UploadNames.safe(file.name)
            let taken = name.map { folder.extensions.contains(UploadNames.fileExtension($0)) } ?? false
            return UploadItem(
                source: file,
                request: .init(rootId: folder.rootId, fileName: name ?? file.name, folder: target(file), size: file.size),
                state: taken && file.size > 0 && file.size <= policy.maxFileBytes ? .waiting : .refused
            )
        }
        counts = UploadCounts(items)
        save()
        start()
        return !audio.files.isEmpty
    }

    public func clearFinished() {
        items.removeAll { $0.state.finished }
        counts = UploadCounts(items)
    }

    /** Leaves out what isn't added yet. What was added stays. */
    public func stop() {
        sender?.cancel()
        items.removeAll { !$0.state.finished }
        noSpace = false
        counts = UploadCounts(items)
        changes += 1
        save()
    }

    /** Ends the queue when the library closes. What is left goes on when it opens again. */
    public func close() {
        closed = true
        sender?.cancel()
        watcher?.cancel()
    }

    /** Sends what is waiting, also after [noSpace]. */
    public func start() {
        guard let policy, sender == nil, !closed else { return }
        noSpace = false
        sender = Task {
            await sendAll(chunkBytes: policy.chunkBytes)
            sender = nil
            // More may have been added while a stopped file was still being let go.
            if Task.isCancelled { start() }
        }
    }

    private func sendAll(chunkBytes: Int) async {
        var unsaved = 0
        while !Task.isCancelled {
            guard let next = items.first(where: { $0.state == .waiting }) else {
                await save()?.value
                // Saving takes a moment, in which more can be added.
                if items.contains(where: { $0.state == .waiting }) { continue }
                return
            }
            if let store, !store.hasRoom(for: next.source.size) {
                noSpace = true
                return
            }
            await send(next, chunkBytes: chunkBytes)
            if closed { return }
            counts = UploadCounts(items)
            unsaved += 1
            if unsaved == Self.saveEvery {
                await save()?.value
                unsaved = 0
            }
        }
    }

    private func send(_ item: UploadItem, chunkBytes: Int) async {
        item.state = .sending(0)
        do {
            let upload = try await ChunkSender(client: client).send(item.source, item.request, chunkBytes: chunkBytes) { sent in
                await MainActor.run { item.state = .sending(sent) }
            }
            let source = item.source
            await Task.detached { source.added() }.value
            item.state = .done(existing: upload.existing == true)
            if let id = upload.scanId {
                scanID = id
                watchScan()
            }
        } catch {
            item.state = .failed(error.serverStatusError?.detail)
        }
    }

    /** Saves in order, away from the main thread. */
    @discardableResult
    private func save() -> Task<Void, Never>? {
        guard let store, resumed, !closed else { return nil }
        let left = items.filter { !$0.state.finished }.map { PendingImport(source: $0.source, request: $0.request) }
        let earlier = saving
        let task = Task.detached {
            await earlier?.value
            store.write(left)
        }
        saving = task
        return task
    }

    /** One watcher follows the latest scan. A long import reloads the shelves now and then, not for every song. */
    private func watchScan() {
        guard watcher == nil else { return }
        watcher = Task {
            while !Task.isCancelled, let id = scanID {
                try? await Task.sleep(for: .seconds(2))
                let scan = try? await client.getLibraryScan(path: .init(scanId: id)).ok.body.json
                if scan?.state == .running { continue }
                if scanID == id { scanID = nil }
                changes += 1
                for _ in 0 ..< 10 where counts.busy { try? await Task.sleep(for: .seconds(1)) }
            }
            watcher = nil
        }
    }
}
