import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/** When a route last worked or failed, and why it failed. */
public struct RouteHealth: Sendable, Equatable {
    public var lastWorked: Date?
    public var lastFailed: Date?
    public var failure: String?
}

/**
 * What the connection to the paired server is doing, for the app's
 * Connection screen: which routes the pairing has, which one requests use,
 * and when each last worked or failed. Holds no addresses or credentials.
 */
public struct ConnectionStatus: Sendable, Equatable {
    /** The pairing can reach the server on the home network. */
    public let hasHome: Bool
    /** The pairing can reach the server through the tailcat tunnel. */
    public let hasAway: Bool
    /** The route requests use now; nil until the next request chooses. */
    public let route: Route?
    public let home: RouteHealth
    public let away: RouteHealth
}

/** Tracks [RouteHealth] for both routes. Thread-safe. */
final class RouteHealthLog: @unchecked Sendable {
    private let lock = NSLock()
    private var health: [Route: RouteHealth] = [:]
    private let now: @Sendable () -> Date

    init(now: @escaping @Sendable () -> Date = Date.init) {
        self.now = now
    }

    func worked(_ route: Route) {
        lock.withLock { health[route, default: RouteHealth()].lastWorked = now() }
    }

    func failed(_ route: Route, _ reason: String) {
        lock.withLock {
            health[route, default: RouteHealth()].lastFailed = now()
            health[route, default: RouteHealth()].failure = reason
        }
    }

    subscript(route: Route) -> RouteHealth {
        lock.withLock { health[route] ?? RouteHealth() }
    }
}

/** A short reason for a failed request, without addresses or other request details. */
func failureReason(_ error: Error) -> String {
    guard let error = error as? URLError else { return "\(type(of: error))" }
    switch error.code {
    case .timedOut: return "timed out"
    case .cannotConnectToHost: return "could not connect"
    case .cannotFindHost: return "address not found"
    case .notConnectedToInternet: return "no network"
    case .networkConnectionLost: return "connection lost"
    case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate,
         .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot:
        return "server identity did not match"
    case .cancelled:
        // A pin mismatch cancels the TLS challenge, so it arrives as cancelled.
        return "cancelled or server identity did not match"
    default: return "network error \(error.code.rawValue)"
    }
}
