import Foundation
import Observation
import OpenAPIRuntime

public enum PairingState {
    case restoring
    case unpaired(LostConnection?)
    /** Paired over tailcat; the server's admin has not approved this device yet (ADR 0015). */
    case awaitingApproval(DeviceConnection, fingerprint: String)
    case connected(DeviceConnection)
}

public enum LostConnection: Equatable, Sendable {
    case revoked
    case storage
    case notApproved
}

/** Why a pairing attempt failed, for the pairing screen. */
public enum PairingFailure: Error, Equatable {
    case invalidCode
    case rejected(String?)
    /** The server's certificate doesn't match the code. */
    case certificate
    case unavailable
    case storage
}

/**
 * The device's pairing: restored from secure storage, made by redeeming a
 * code, and lost when the user forgets it or the server revokes it.
 */
@MainActor
@Observable
public final class PairingModel {
    public private(set) var state: PairingState = .restoring
    public private(set) var busy = false

    private let store: CredentialStore
    private let redeemer: Redeeming
    private let connect: (PairingRecord, @escaping @Sendable () -> Void) -> DeviceConnection
    private let approvalPoll: TimeInterval
    private let now: () -> Date
    private var approvalTask: Task<Void, Never>?

    /** The server's pending window; a device not approved by then is dropped. */
    static let pendingLifetime: TimeInterval = 24 * 60 * 60

    public init(
        store: CredentialStore,
        redeemer: Redeeming,
        approvalPoll: TimeInterval = 5,
        now: @escaping () -> Date = Date.init,
        connect: @escaping (PairingRecord, @escaping @Sendable () -> Void) -> DeviceConnection
    ) {
        self.store = store
        self.redeemer = redeemer
        self.approvalPoll = approvalPoll
        self.now = now
        self.connect = connect
    }

    /** The approved connection, if any. */
    public var connection: DeviceConnection? {
        if case let .connected(connection) = state { return connection }
        return nil
    }

    /** The saved connection, approved or not. */
    private var current: DeviceConnection? {
        switch state {
        case let .connected(connection), let .awaitingApproval(connection, _): connection
        default: nil
        }
    }

    public func restore() {
        guard case .restoring = state else { return }
        do {
            if let record = try store.read() {
                adopt(record)
            } else {
                state = .unpaired(nil)
            }
        } catch {
            state = .unpaired(.storage)
        }
    }

    public func pair(_ text: String, deviceName: String) async throws(PairingFailure) {
        guard !busy, current == nil else { return }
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
        do { try store.write(record) } catch { throw .storage }
        if current == nil { adopt(record) }
    }

    public func forget() throws(PairingFailure) {
        guard let connection = current else { return }
        do { try store.clear() } catch { throw .storage }
        drop(connection, reason: nil)
    }

    /** Clears a saved pairing that could not be read, so the user can pair again. */
    public func forgetUnreadable() {
        guard case .unpaired(.storage) = state else { return }
        try? store.clear()
        state = .unpaired(nil)
    }

    public func networkChanged() {
        current?.networkChanged()
    }

    private func adopt(_ record: PairingRecord) {
        // Weak: the connection's routes hold this closure, so a strong reference would keep it alive.
        let made = WeakConnection()
        let connection = connect(record) { [weak self] in
            Task { @MainActor in
                guard let self, let revoked = made.value, self.current === revoked else { return }
                self.lose(revoked, reason: .revoked)
            }
        }
        made.value = connection
        guard let pending = record.pending else {
            state = .connected(connection)
            return
        }
        state = .awaitingApproval(connection, fingerprint: pending.fingerprint)
        approvalTask = Task { [weak self] in await self?.awaitApproval(connection, since: pending.since) }
    }

    /**
     * Polls, backing off, until the server answers as for an approved device.
     * A 401 revokes through the connection. A dismissed or expired device gets
     * no answer through the tunnel, so give up when the server's pending window ends.
     */
    private func awaitApproval(_ connection: DeviceConnection, since: Date) async {
        var pause = approvalPoll
        while isWaiting(for: connection), !Task.isCancelled {
            // Ask first: a device approved while the app was closed must not expire unasked.
            let approved = (try? await connection.client.getHealth().ok) != nil
            guard isWaiting(for: connection) else { return }
            if !approved, now().timeIntervalSince(since) >= Self.pendingLifetime {
                lose(connection, reason: .notApproved)
                return
            }
            if approved {
                // The server holds the approval; a failed save only means asking again after a restart.
                try? store.write(connection.record.approving())
                state = .connected(connection)
                return
            }
            try? await Task.sleep(nanoseconds: UInt64(pause * 1_000_000_000))
            pause = min(pause * 2, approvalPoll * 12) // at most once a minute
        }
    }

    private func isWaiting(for connection: DeviceConnection) -> Bool {
        if case let .awaitingApproval(waiting, _) = state { return waiting === connection }
        return false
    }

    private func lose(_ connection: DeviceConnection, reason: LostConnection) {
        let cleared = (try? store.clear()) != nil
        drop(connection, reason: cleared ? reason : .storage)
    }

    private func drop(_ connection: DeviceConnection, reason: LostConnection?) {
        approvalTask?.cancel()
        approvalTask = nil
        connection.close()
        state = .unpaired(reason)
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

/** Lets the revocation callback refer to its own connection without keeping it alive. */
private final class WeakConnection: @unchecked Sendable {
    weak var value: DeviceConnection?
}
