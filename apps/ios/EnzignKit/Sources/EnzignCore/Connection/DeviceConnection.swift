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
    /** What this device keeps for listening without a connection; nil for the library inside the app. */
    public let downloads: DownloadFolder?
    /**
     * Answers from what this device kept, and fails at once for anything else.
     * Nil for the library inside this app.
     */
    public let savedClient: Client?
    /** Names this pairing's device-local data. */
    public let storageKey: String
    /** What played before, or nil for the library inside this app. */
    public let savedAudio: SavedAudio?
    /** For the text of shared books, or nil for the library inside this app. */
    public let bookFolder: BookFolder?
    private let answers: AnswerStore?
    private let change: ChangeMark?

    /** Whether this is the library inside this app rather than a server's. */
    public var onDevice: Bool { record.onDevice }

    public init(
        record: PairingRecord, pairingID: UUID, networking: Networking, place: DownloadPlace? = nil,
        caches: ServerCaches? = nil, quality: AwayQuality? = nil,
        unauthorized: @escaping @Sendable () -> Void
    ) {
        self.record = record
        storageKey = pairingID.uuidString
        // The library inside this app is as quick to ask.
        let folder = record.onDevice ? nil : caches?.folder(for: pairingID)
        bookFolder = folder.map { BookFolder(url: $0.appendingPathComponent("books", isDirectory: true)) }
        change = folder.map { ChangeMark(file: $0.appendingPathComponent("changed")) }
        answers = folder.map { AnswerStore(folder: $0.appendingPathComponent("answers")) }
        let home = record.lan.flatMap { try? PinnedServer(address: $0.address, pin: $0.pin) }
        let routes = ServerRoutes(
            record: record,
            tunnels: networking.tunnels,
            transports: RouteTransports(
                home: home.map { networking.pinnedTransport($0, timeout: 30) },
                // Short: an unreachable home address must not delay the tunnel.
                homeProbe: home.map { networking.pinnedTransport($0, timeout: 3) },
                away: networking.loopbackTransport(timeout: 30)
            ),
            quality: quality,
            unauthorized: unauthorized
        )
        self.routes = routes
        savedAudio = folder.map { SavedAudio(folder: $0.appendingPathComponent("audio"), savesData: { routes.savesData }) }
        let kept = record.onDevice ? nil : place.map { DownloadFolder($0.folder(pairingID)) }
        downloads = kept
        // Downloads answer first, then what this device keeps from the last visit, then the server.
        let withDownloads = { (next: any ClientTransport) in
            makeClient(kept.map { SavedAnswers(server: next, folder: $0) } ?? next)
        }
        if let answers {
            client = withDownloads(SavingTransport(next: routes, answers: answers, change: change))
            savedClient = withDownloads(SavingTransport(next: routes, answers: answers, change: change, onlySaved: true))
        } else {
            client = withDownloads(routes)
            savedClient = nil
        }
    }

    /** Call before loading lists again after this app changed the library. The old ones no longer show. */
    public func libraryChanged() { change?.set() }

    /** The device changed networks, so the next request tries home first. */
    public func networkChanged() { routes.networkChanged() }

    public func close() {
        savedAudio?.close()
        bookFolder?.close()
        answers?.close()
        routes.close()
    }
}
