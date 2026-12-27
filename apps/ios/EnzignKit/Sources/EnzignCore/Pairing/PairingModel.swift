import EnzignAPI
import Foundation
import Observation
import OpenAPIRuntime

/** The device's screen lock, supplied by the app. */
@MainActor
public protocol AdminAuthenticating {
    func authenticate() async throws(PairingFailure)
}

/** Saved pairings and the single connection that can use them. */
@MainActor
@Observable
public final class PairingModel {
    public static let limit = 8
    public private(set) var state: PairingState = .restoring
    public private(set) var busy = false
    public private(set) var identity: Components.Schemas.Me?
    public var entries: [SavedPairing] { index.entries }
    public var activeID: UUID? { index.activeID }
    public var activeEntry: SavedPairing? { entries.first { $0.id == activeID } }

    private var index = PairingIndex()
    private let store: SavedPairings
    private let redeemer: Redeeming
    private let authenticate: AdminAuthenticating
    private let engine: EngineQueue?
    private let downloads: DownloadPlace?
    private let caches: ServerCaches?
    private let connect: (PairingRecord, UUID, @escaping @Sendable () -> Void) -> DeviceConnection
    private let beforeDisconnect: () -> Void
    private let approvalPoll: TimeInterval
    private let now: () -> Date
    @ObservationIgnored private var approvalTask: Task<Void, Never>?
    @ObservationIgnored private var identityTask: Task<Void, Never>?
    private var storageLoaded = false

    static let pendingLifetime: TimeInterval = 24 * 60 * 60
    /** About four minutes of checks. A dismissed device's key is dropped, so over a tunnel it looks like a server that is away. */
    static let maxUnanswered = 8

    public init(
        credentials: CredentialStore,
        settings: KeyValueStore,
        redeemer: Redeeming,
        adminAuthentication: AdminAuthenticating,
        engine: LocalEngine? = nil,
        downloads: DownloadPlace? = nil,
        caches: ServerCaches? = nil,
        approvalPoll: TimeInterval = 5,
        now: @escaping () -> Date = Date.init,
        beforeDisconnect: @escaping () -> Void = {},
        connect: @escaping (PairingRecord, UUID, @escaping @Sendable () -> Void) -> DeviceConnection
    ) {
        store = SavedPairings(credentials: credentials, settings: settings)
        self.redeemer = redeemer
        authenticate = adminAuthentication
        self.engine = engine.map(EngineQueue.init)
        self.downloads = downloads
        self.caches = caches
        self.approvalPoll = approvalPoll
        self.now = now
        self.beforeDisconnect = beforeDisconnect
        self.connect = connect
    }

    public var connection: DeviceConnection? {
        if case let .connected(connection) = state { return connection }
        return nil
    }

    private var current: DeviceConnection? {
        switch state {
        case let .connected(connection), let .awaitingApproval(connection, _): connection
        default: nil
        }
    }

    public func restore() {
        guard case .restoring = state else { return }
        do {
            var restored = try store.load()
            // Defaults can be restored to a different device. Keychain records cannot.
            restored.entries = restored.entries.filter { entry in
                if entry.onDevice { return true }
                do { return try store.credentials.read(id: entry.id) != nil }
                catch { return true }
            }
            if !restored.entries.contains(where: { $0.id == restored.activeID }) { restored.activeID = nil }
            try commit(restored)
            storageLoaded = true
            engine?.sweep()
            downloads?.sweep(keeping: entries.map(\.id))
            caches?.sweep(keeping: entries.map(\.id))
            if let entry = activeEntry, entry.onDevice {
                Task { await restoreOnDevice(entry.id) }
                return
            }
            guard let id = activeID, let record = try store.credentials.read(id: id) else {
                state = .unpaired(nil)
                return
            }
            adopt(record, id: id)
        } catch {
            state = .unpaired(.storage)
        }
    }

    public func pair(_ text: String, deviceName: String) async throws(PairingFailure) {
        guard storageLoaded else { throw .storage }
        guard !busy else { throw .busy }
        guard entries.count < Self.limit else { throw .limit }
        let code: PairingCode
        do { code = try PairingCode.parse(text) } catch { throw .invalidCode }
        busy = true
        defer { busy = false }
        let record: PairingRecord
        do {
            record = try await redeemer.redeem(code, deviceName: deviceName, now: now())
        } catch {
            throw Self.failure(error)
        }
        let saved = store.entry(for: record, among: entries)
        var updated = index
        updated.entries.append(saved)
        do {
            // Publish the new entry before its Keychain write. Restore discards
            // missing items, or retains a completed item without switching.
            try store.save(updated)
            try store.credentials.write(record, id: saved.id)
            updated.activeID = saved.id
            try commit(updated)
        } catch {
            try? store.credentials.clear(id: saved.id)
            try? store.save(index)
            throw .storage
        }
        disconnect()
        adopt(record, id: saved.id)
    }

    public func switchTo(_ id: UUID) async throws(PairingFailure) {
        guard !busy else { throw .busy }
        guard current == nil || activeID != id,
              let entry = entries.first(where: { $0.id == id }) else { return }
        if entry.onDevice { return try await openOnDevice() }
        busy = true
        defer { busy = false }
        let record: PairingRecord
        do {
            guard let saved = try store.credentials.read(id: id) else { throw PairingFailure.storage }
            record = saved
        } catch { throw .storage }
        // A cached member role may be stale, so only the server's current answer skips
        // the screen lock. Pending, offline or unknown pairings fail closed.
        var verified: DeviceConnection?
        if entry.role == .member, record.pending == nil {
            let candidate = makeConnection(record, id: id)
            if (try? await candidate.client.getMe().ok.body.json)?.profile.role == .member {
                verified = candidate
            } else {
                candidate.close()
            }
        }
        if verified == nil { try await authenticate.authenticate() }
        guard entries.contains(where: { $0.id == id }) else {
            verified?.close()
            return
        }
        do {
            var updated = index
            updated.activeID = id
            try commit(updated)
        } catch {
            verified?.close()
            throw .storage
        }
        disconnect()
        adopt(record, id: id, connection: verified)
    }

    public func remove(_ id: UUID) throws(PairingFailure) {
        guard !busy else { throw .busy }
        if let engine, entries.first(where: { $0.id == id })?.onDevice == true { return deleteOnDevice(id, engine) }
        do { try removeSaved(id, reason: nil) } catch { throw .storage }
    }

    /** Deletes before unlisting, so an app closed in between still lists what is left. */
    private func deleteOnDevice(_ id: UUID, _ engine: EngineQueue) {
        busy = true
        let wasActive = activeID == id
        if wasActive {
            disconnect()
            state = .restoring
        }
        Task {
            let deleted = await engine.delete()
            busy = false
            if deleted { try? removeSaved(id, reason: nil) }
            // Still listed, so choosing it again tries again.
            if wasActive, case .restoring = state { state = .unpaired(deleted ? nil : .onDevice) }
        }
    }

    /** Recovers from an unreadable legacy item or removes just the failed active record. */
    public func forgetUnreadable() throws(PairingFailure) {
        guard case .unpaired(.storage) = state else { return }
        if let activeID {
            try remove(activeID)
        } else {
            do { _ = try store.load() } catch {
                // An unreadable index may still reference other Keychain items.
                guard !storageLoaded else { throw .storage }
                do { try store.discardUnreadableLegacy() } catch { throw .storage }
            }
            state = .restoring
            restore()
            if case .unpaired(.storage) = state { throw .storage }
        }
    }

    /** Whether this build can keep a library on the device. */
    public var playsOnDevice: Bool { engine != nil }

    /** Opens the library inside this app, listing it the first time. It needs no server or screen lock. */
    public func openOnDevice() async throws(PairingFailure) {
        guard storageLoaded else { throw .storage }
        guard !busy else { throw .busy }
        if connection?.onDevice == true { return }
        var updated = index
        let entry = entries.first(where: \.onDevice) ?? .thisDevice()
        if !entries.contains(entry) {
            guard entries.count < Self.limit else { throw .limit }
            updated.entries.append(entry)
        }
        updated.activeID = entry.id
        busy = true
        defer { busy = false }
        guard let engine else { throw .onDevice }
        let record = try await engine.open()
        do { try commit(updated) } catch {
            engine.close()
            throw .storage
        }
        disconnect()
        adopt(record, id: entry.id)
    }

    /** Call when the app returns to the foreground. */
    public func resumeOnDevice() {
        guard let connection, connection.onDevice, let engine, let id = activeID else { return }
        Task {
            if await engine.resume() { return }
            guard self.connection === connection, !busy else { return }
            disconnect()
            state = .restoring
            await restoreOnDevice(id)
        }
    }

    func engineIdle() async {
        await engine?.idle()
        while busy { await Task.yield() }
    }

    private func restoreOnDevice(_ id: UUID) async {
        busy = true
        let record = try? await engine?.open()
        busy = false
        if let record { adopt(record, id: id) } else { state = .unpaired(.onDevice) }
    }

    public func networkChanged() {
        guard let current else { return }
        Task {
            await Task.detached { current.networkChanged() }.value
            if self.current === current, identity == nil, let connection, let activeID {
                refreshIdentity(connection, id: activeID)
            }
        }
    }

    public func refreshIdentity() {
        if let connection, let activeID { refreshIdentity(connection, id: activeID) }
    }

    private func commit(_ updated: PairingIndex) throws {
        try store.save(updated)
        index = updated
    }

    private func makeConnection(_ record: PairingRecord, id: UUID) -> DeviceConnection {
        // Nobody can revoke the app's own library, and removing it deletes files.
        if record.onDevice { return connect(record, id) {} }
        return connect(record, id) { [weak self] in
            Task { @MainActor in self?.lose(id, reason: .revoked) }
        }
    }

    private func adopt(_ record: PairingRecord, id: UUID, connection existing: DeviceConnection? = nil) {
        let connection = existing ?? makeConnection(record, id: id)
        if let pending = record.pending {
            state = .awaitingApproval(connection, fingerprint: pending.fingerprint)
            approvalTask = Task { [weak self] in await self?.awaitApproval(connection, id: id, since: pending.since) }
        } else {
            state = .connected(connection)
            refreshIdentity(connection, id: id)
        }
    }

    private func refreshIdentity(_ connection: DeviceConnection, id: UUID) {
        identityTask?.cancel()
        identityTask = Task { [weak self] in
            guard let me = try? await connection.client.getMe().ok.body.json,
                  !Task.isCancelled, let self, self.connection === connection,
                  let offset = self.entries.firstIndex(where: { $0.id == id }) else { return }
            self.identity = me
            guard !connection.onDevice else { return }
            var updated = self.index
            updated.entries[offset].displayName = me.profile.displayName
            updated.entries[offset].role = me.profile.role
            if updated.entries[offset] != self.entries[offset] { try? self.commit(updated) }
        }
    }

    private func awaitApproval(_ connection: DeviceConnection, id: UUID, since: Date) async {
        var pause = approvalPoll
        var unanswered = 0
        while current === connection, !Task.isCancelled {
            // Check first: a device approved while the app was closed can still connect.
            do {
                _ = try await connection.client.getHealth().ok
                guard current === connection, !Task.isCancelled else { return }
                try? store.credentials.write(connection.record.approving(), id: id)
                state = .connected(connection)
                refreshIdentity(connection, id: id)
                return
            } catch {
                guard current === connection, !Task.isCancelled else { return }
                if error.serverStatus == 401 {
                    lose(id, reason: .revoked)
                    return
                }
                // One failure proves nothing: the server may be restarting, or the phone offline.
                let refused = error.serverStatus == 403
                unanswered = refused ? 0 : unanswered + 1
                if refused || unanswered >= Self.maxUnanswered, now().timeIntervalSince(since) >= Self.pendingLifetime {
                    lose(id, reason: .notApproved)
                    return
                }
            }
            try? await Task.sleep(for: .seconds(pause))
            pause = min(pause * 2, approvalPoll * 12)
        }
    }

    private func lose(_ id: UUID, reason: LostConnection) {
        do { try removeSaved(id, reason: reason) } catch {
            if activeID == id {
                disconnect()
                state = .unpaired(.storage)
            }
        }
    }

    private func removeSaved(_ id: UUID, reason: LostConnection?) throws {
        guard let entry = entries.first(where: { $0.id == id }) else { return }
        var updated = index
        updated.entries.removeAll { $0.id == id }
        let wasActive = activeID == id
        if wasActive { updated.activeID = nil }
        if !entry.onDevice { try store.credentials.clear(id: id) }
        // Until a later launch confirms the index, the legacy item could migrate this pairing back.
        if id == SavedPairings.migratedID { try store.credentials.clear(id: nil) }
        try commit(updated)
        if wasActive {
            disconnect()
            state = .unpaired(reason)
        }
        downloads?.remove(id)
        caches?.remove(id)
    }

    private func disconnect() {
        approvalTask?.cancel()
        approvalTask = nil
        identityTask?.cancel()
        identityTask = nil
        identity = nil
        if let current {
            beforeDisconnect()
            current.close()
            if current.onDevice { engine?.close() }
        }
    }

    static func failure(_ error: Error) -> PairingFailure {
        let underlying = (error as? ClientError)?.underlyingError ?? error
        if underlying is InvalidPairing { return .invalidCode }
        if let refusal = error.serverStatusError { return .rejected(refusal.detail) }
        if underlying is DecodingError { return .rejected(nil) }
        if let failure = underlying as? URLError, Self.certificateFailures.contains(failure.code) { return .certificate }
        return .unavailable
    }

    // A refused pin cancels the TLS challenge, which URLSession reports as cancelled.
    private static let certificateFailures: Set<URLError.Code> = [
        .cancelled, .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate,
        .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot,
    ]
}
