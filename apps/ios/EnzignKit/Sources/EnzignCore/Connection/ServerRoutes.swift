import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import HTTPTypes
import OpenAPIRuntime

/** A running loopback bridge to one tailcat server (ADR 0015). */
public protocol Tunnel: Sendable {
    /** The bridge's loopback origin and secret prefix, ending in a slash. */
    var baseURL: URL { get }
    func close()
}

/** Opens tailcat tunnels. Tests substitute a fake. */
public protocol Tunnels: Sendable {
    func newDeviceKey() -> String
    /** Throws unless [address] is a usable tailcat address. */
    func checkAddress(_ address: String) throws
    func open(address: String, deviceKey: String) throws -> Tunnel
}

/** A transport that can cancel requests and release its underlying session. */
public protocol ClosingTransport: ClientTransport {
    func close()
}

/** The transports a connection sends through. The app builds them on URLSession. */
public struct RouteTransports: Sendable {
    /** Pinned to the home server's certificate. */
    public let home: (any ClientTransport)?
    /** The same pinning with short timeouts, to check whether home answers. */
    public let homeProbe: (any ClientTransport)?
    /** Plain HTTP to the tunnel's loopback bridge. */
    public let away: any ClientTransport

    public init(home: (any ClientTransport)?, homeProbe: (any ClientTransport)?, away: any ClientTransport) {
        self.home = home
        self.homeProbe = homeProbe
        self.away = away
    }
}

/**
 * Reaches a paired server at home over pinned HTTPS or away through the
 * tailcat tunnel (ADR 0015). Callers address the server's API as one origin;
 * each request goes to the route [selector] picks. The bearer credential goes
 * only to the pinned home server. An idempotent request that fails at home is
 * retried once away.
 */
public final class ServerRoutes: ClientTransport, @unchecked Sendable {
    public let home: PinnedServer?
    private let credential: String?
    private let embedded: Bool
    private let away: RemoteConnection?
    private let tunnels: Tunnels
    private let transports: RouteTransports
    private let quality: AwayQuality?
    private let unauthorized: @Sendable () -> Void
    private let lock = NSLock()
    private var tunnel: Tunnel?
    private var lastTunnelFailure: ContinuousClock.Instant?
    private var reopenAfter: ContinuousClock.Instant?
    private var closed = false
    private let health = RouteHealthLog()
    public private(set) var selector: RouteSelector!

    public init(
        record: PairingRecord,
        tunnels: Tunnels,
        transports: RouteTransports,
        quality: AwayQuality? = nil,
        unauthorized: @escaping @Sendable () -> Void
    ) {
        home = record.lan.flatMap { try? PinnedServer(address: $0.address, pin: $0.pin) }
        credential = record.lan?.credential
        embedded = record.onDevice && home?.host == "127.0.0.1" && record.remote == nil
        away = record.remote
        self.tunnels = tunnels
        self.transports = transports
        self.quality = quality
        self.unauthorized = unauthorized
        selector = RouteSelector(hasHome: home != nil, hasAway: away != nil) { [weak self] in
            await self?.probeHome() ?? false
        }
    }

    public func send(
        _ request: HTTPRequest,
        body: HTTPBody?,
        baseURL _: URL,
        operationID: String
    ) async throws -> (HTTPResponse, HTTPBody?) {
        let first = await selector.select()
        do {
            return try await sendVia(first, request, body, operationID)
        } catch {
            if Task.isCancelled || error is CancellationError { throw error }
            if first == .home { failedHome(error) }
            let retry = await selector.select()
            guard request.method == .get || request.method == .head,
                  retry != first || retryEmbeddedRead(error) else { throw error }
            do {
                return try await sendVia(retry, request, nil, operationID)
            } catch {
                if retry == .home, !Task.isCancelled, !(error is CancellationError) { failedHome(error) }
                throw error
            }
        }
    }

    // A cold loopback TLS connection can close before URLSession finishes
    // the handshake. Retry one read through the same pinned transport.
    private func retryEmbeddedRead(_ error: Error) -> Bool {
        guard embedded, let error = error as? URLError else { return false }
        switch error.code {
        case .secureConnectionFailed, .networkConnectionLost, .timedOut: return true
        default: return false
        }
    }

    /** Which routes this pairing has, which one is in use and how each has fared. */
    public var status: ConnectionStatus {
        ConnectionStatus(
            hasHome: home != nil, hasAway: away != nil, route: selector.chosen,
            home: health[.home], away: health[.away]
        )
    }

    /** Whether tracks come as smaller copies now, which the server has to prepare. */
    public var savesData: Bool {
        // A pairing with only one route never has to choose.
        quality?.savesData == true && away != nil && (home == nil || selector.chosen == .away)
    }

    /**
     * A media request for [path] on [route], such as a track's mediaUrl with a
     * formats query. A download stays on the device, so it is worth the size of the [original].
     */
    public func mediaRequest(path: String, route: Route, original: Bool = false) throws -> URLRequest {
        try checkOpen()
        let logical = try PairedOrigin.mediaURL(path)
        var request: URLRequest
        switch route {
        case .home:
            guard let home, let credential else { throw URLError(.cannotFindHost) }
            request = URLRequest(url: try rebase(logical, onto: home.origin))
            request.setValue("Bearer \(credential)", forHTTPHeaderField: "Authorization")
        case .away:
            let saves = !original && quality?.savesData == true
            let asked = saves ? try PairedOrigin.mediaURL(AwayQuality.savingData(path)) : logical
            request = URLRequest(url: try rebase(asked, onto: try openTunnel().baseURL))
        }
        return request
    }

    /** Reports a media response, so failures and revocations count as for API calls. */
    public func mediaFinished(route: Route, url: URL?, status: Int?) {
        if route == .away, status == nil || status == 502 {
            let reason = status == 502 ? "the tunnel could not reach the server" : "media request failed"
            if let url { failedTunnel(url: url, reason: reason) }
            return
        }
        guard let status else {
            health.failed(route, "media request failed")
            return selector.failed(route)
        }
        record(route, status: status)
    }

    public func networkChanged() {
        lock.withLock {
            dropTunnel()
            lastTunnelFailure = nil
            reopenAfter = nil
            selector.networkChanged()
        }
    }

    public func close() {
        let open: Tunnel? = lock.withLock {
            closed = true
            defer { tunnel = nil }
            return tunnel
        }
        open?.close()
        (transports.home as? ClosingTransport)?.close()
        (transports.homeProbe as? ClosingTransport)?.close()
        (transports.away as? ClosingTransport)?.close()
    }

    private func checkOpen() throws {
        try Task.checkCancellation()
        if lock.withLock({ closed }) { throw CancellationError() }
    }

    private func sendVia(
        _ route: Route,
        _ request: HTTPRequest,
        _ body: HTTPBody?,
        _ operationID: String
    ) async throws -> (HTTPResponse, HTTPBody?) {
        try checkOpen()
        var routed = request
        routed.headerFields[.authorization] = nil
        switch route {
        case .home:
            guard let home, let credential, let transport = transports.home else { throw URLError(.cannotFindHost) }
            routed.headerFields[.authorization] = "Bearer \(credential)"
            let result = try await transport.send(routed, body: body, baseURL: home.apiBase, operationID: operationID)
            record(.home, status: result.0.status.code)
            return result
        case .away:
            if quality?.savesData == true { routed.path = routed.path.map(AwayQuality.savingData) }
            let base: URL
            do {
                base = try await Task.detached { try self.openTunnel().baseURL }.value
            } catch {
                if !Task.isCancelled, !(error is CancellationError) {
                    health.failed(.away, failureReason(error))
                }
                throw error
            }
            do {
                let result = try await transports.away.send(
                    routed, body: body, baseURL: base.appendingPathComponent("api/v1"), operationID: operationID
                )
                mediaFinished(route: .away, url: base, status: result.0.status.code)
                return result
            } catch {
                if !Task.isCancelled, !(error is CancellationError) {
                    failedTunnel(url: base, reason: failureReason(error))
                }
                throw error
            }
        }
    }

    private func record(_ route: Route, status: Int) {
        health.worked(route)
        if status == 401 { unauthorized() }
    }

    private func failedHome(_ error: Error) {
        health.failed(.home, failureReason(error))
        selector.failed(.home)
    }

    private func failedTunnel(url: URL, reason: String) {
        lock.withLock {
            guard let tunnel, url.absoluteString.hasPrefix(tunnel.baseURL.absoluteString) else { return }
            health.failed(.away, reason)
            dropTunnel()
            selector.failed(.away)
            let now = ContinuousClock().now
            if let lastTunnelFailure, now - lastTunnelFailure < .seconds(1) {
                reopenAfter = now + .seconds(1)
            }
            lastTunnelFailure = now
        }
    }

    // Called with the lock held, so the old bridge closes before a replacement opens.
    private func dropTunnel() {
        tunnel?.close()
        tunnel = nil
    }

    private func openTunnel() throws -> Tunnel {
        try lock.withLock {
            if closed { throw CancellationError() }
            if let tunnel { return tunnel }
            guard let away else { throw URLError(.cannotFindHost) }
            let now = ContinuousClock().now
            if let reopenAfter, now < reopenAfter { throw URLError(.cannotConnectToHost) }
            do {
                let opened = try tunnels.open(address: away.address, deviceKey: away.deviceKey)
                tunnel = opened
                return opened
            } catch {
                reopenAfter = ContinuousClock().now + .seconds(1)
                selector.failed(.away)
                throw error
            }
        }
    }

    private func probeHome() async -> Bool {
        guard let home, let credential, let probe = transports.homeProbe else { return false }
        var request = HTTPRequest(method: .get, scheme: nil, authority: nil, path: "/system/health")
        request.headerFields[.authorization] = "Bearer \(credential)"
        do {
            try checkOpen()
            // Any answer from the pinned server means home is reachable.
            _ = try await probe.send(request, body: nil, baseURL: home.apiBase, operationID: "getHealth")
            health.worked(.home)
            return true
        } catch {
            health.failed(.home, "home did not answer: " + failureReason(error))
            return false
        }
    }
}

/** Moves [logical]'s path and query under [base]. */
func rebase(_ logical: URL, onto base: URL) throws -> URL {
    guard let parts = URLComponents(url: logical, resolvingAgainstBaseURL: false),
          var target = URLComponents(url: base, resolvingAgainstBaseURL: false)
    else { throw URLError(.badURL) }
    let prefix = target.percentEncodedPath.hasSuffix("/") ? String(target.percentEncodedPath.dropLast()) : target.percentEncodedPath
    target.percentEncodedPath = prefix + parts.percentEncodedPath
    target.percentEncodedQuery = parts.percentEncodedQuery
    guard let url = target.url else { throw URLError(.badURL) }
    return url
}

/**
 * The paired server as one stable origin, whichever route reaches it. The
 * name is reserved (RFC 6761), so a request that escapes routing can't resolve.
 */
public enum PairedOrigin {
    public static let origin = URL(string: "https://paired-server.invalid")!
    public static let apiBase = URL(string: "https://paired-server.invalid/api/v1")!

    /** The logical URL of a server-relative media path the API returned. */
    public static func mediaURL(_ relative: String) throws -> URL {
        guard relative.hasPrefix("/"), !relative.hasPrefix("//"), !relative.contains("\\"),
              let url = URL(string: relative, relativeTo: origin)?.absoluteURL,
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme == "https", parts.host == origin.host, parts.port == nil,
              parts.user == nil, parts.password == nil, parts.fragment == nil
        else { throw InvalidPairing("media URL outside the paired server") }
        return url
    }
}
