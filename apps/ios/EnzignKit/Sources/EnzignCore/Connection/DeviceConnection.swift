import EnzignAPI
import Foundation
import OpenAPIRuntime

/** What the platform supplies to reach servers: pinned HTTPS, loopback HTTP and tunnels. */
public protocol Networking: Sendable {
    var tunnels: Tunnels { get }
    /** A transport that trusts only [server]'s pinned certificate and sends nothing elsewhere. */
    func pinnedTransport(_ server: PinnedServer, timeout: TimeInterval) -> any ClientTransport
    /** A transport for a tunnel's loopback bridge. */
    func loopbackTransport(timeout: TimeInterval) -> any ClientTransport
}

/**
 * A paired server, reached at home or away (ADR 0015). [client] sends every
 * API call through [routes]; media requests come from [routes] as well.
 */
public final class DeviceConnection: Sendable {
    public let record: PairingRecord
    public let routes: ServerRoutes
    public let client: Client

    public init(record: PairingRecord, networking: Networking, unauthorized: @escaping @Sendable () -> Void) {
        self.record = record
        let home = record.lan.flatMap { try? PinnedServer(address: $0.address, pin: $0.pin) }
        routes = ServerRoutes(
            record: record,
            tunnels: networking.tunnels,
            transports: RouteTransports(
                home: home.map { networking.pinnedTransport($0, timeout: 30) },
                // Short: an unreachable home address must not delay the tunnel.
                homeProbe: home.map { networking.pinnedTransport($0, timeout: 3) },
                away: networking.loopbackTransport(timeout: 30)
            ),
            unauthorized: unauthorized
        )
        client = makeClient(routes)
    }

    /** Names this pairing's device-local data. */
    public var storageKey: String { record.storageKey }

    /** The device changed networks, so the next request tries home first. */
    public func networkChanged() { routes.selector.networkChanged() }

    public func close() { routes.close() }
}
