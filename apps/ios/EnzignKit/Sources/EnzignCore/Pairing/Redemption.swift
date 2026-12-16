import EnzignAPI
import Foundation

/** Redeems a pairing code with the server and returns what to save. */
public protocol Redeeming: Sendable {
    func redeem(_ code: PairingCode, deviceName: String, now: Date) async throws -> PairingRecord
}

/** Redeems codes through the platform's [Networking]. */
public struct Redeemer: Redeeming {
    private let networking: Networking

    public init(networking: Networking) {
        self.networking = networking
    }

    public func redeem(_ code: PairingCode, deviceName: String, now: Date) async throws -> PairingRecord {
        switch code {
        case let .home(server, id, code):
            return try await redeemHome(server: server, id: id, code: code, deviceName: deviceName)
        case let .remote(address, code):
            return try await redeemRemote(address: address, code: code, deviceName: deviceName, now: now)
        }
    }

    /** Redeems a home-only code over pinned HTTPS. The device is approved at once. */
    private func redeemHome(server: PinnedServer, id: String, code: String, deviceName: String) async throws -> PairingRecord {
        let transport = networking.pinnedTransport(server, timeout: 30)
        defer { (transport as? ClosingTransport)?.close() }
        let client = makeClient(transport, serverURL: server.apiBase)
        let device = try await client.redeemPairing(
            body: .json(.init(code: code, deviceName: deviceName, pairingId: id))
        ).ok.body.json
        guard let lan = device.lan,
              let returned = try? PinnedServer(address: lan.address, pin: lan.pin),
              returned == server
        else { throw InvalidPairing("server did not return the pinned home connection") }
        return try PairingRecord(lan: lan)
    }

    /**
     * Redeems a tailcat invite through a tunnel to its pairing-only address,
     * authenticated as a new device key that the server binds on success. The
     * server key in the invite authenticates the tunnel, so the returned home
     * address and pin need no further check. The device then waits for approval.
     */
    private func redeemRemote(address: String, code: String, deviceName: String, now: Date) async throws -> PairingRecord {
        let tunnels = networking.tunnels
        try tunnels.checkAddress(address)
        let deviceKey = tunnels.newDeviceKey()
        let tunnel = try await Task.detached { try tunnels.open(address: address, deviceKey: deviceKey) }.value
        defer { tunnel.close() }
        let transport = networking.loopbackTransport(timeout: 60)
        defer { (transport as? ClosingTransport)?.close() }
        let client = makeClient(
            transport,
            serverURL: tunnel.baseURL.appendingPathComponent("api/v1")
        )
        let device = try await client.redeemPairing(
            body: .json(.init(code: code, deviceName: deviceName))
        ).ok.body.json
        do {
            try tunnels.checkAddress(device.serverAddress)
            // Older servers omit the status: approved.
            var pending: PendingApproval?
            if device.status == .pending {
                guard let fingerprint = device.fingerprint else { throw InvalidPairing("pending device has no fingerprint") }
                pending = PendingApproval(fingerprint: fingerprint, since: now)
            }
            return try PairingRecord(
                lan: device.lan,
                remote: RemoteConnection(address: device.serverAddress, deviceKey: deviceKey),
                pending: pending
            )
        } catch {
            throw InvalidPairing("server returned an invalid pairing")
        }
    }
}
