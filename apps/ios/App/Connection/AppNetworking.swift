import EnzignCore
import Foundation
import HTTPTypes
import Network
import OpenAPIRuntime
import OpenAPIURLSession

/** URLSession transports for pinned home servers and the tailcat bridge. */
struct AppNetworking: Networking {
    let tunnels: Tunnels = TailcatTunnels()

    func pinnedTransport(_ server: PinnedServer, timeout: TimeInterval) -> any ClientTransport {
        transport(URLSession.enzign(server: server, timeout: timeout))
    }

    func loopbackTransport(timeout: TimeInterval) -> any ClientTransport {
        transport(URLSession.enzign(server: nil, timeout: timeout))
    }

    // Buffered, so every request is a plain data task and the session delegate checks the pin.
    private func transport(_ session: URLSession) -> any ClientTransport {
        SessionTransport(session: session)
    }
}

private struct SessionTransport: ClosingTransport {
    let session: URLSession
    let transport: URLSessionTransport

    init(session: URLSession) {
        self.session = session
        transport = URLSessionTransport(configuration: .init(
            session: session, httpBodyProcessingMode: .buffered, requestOverrides: nil
        ))
    }

    func send(
        _ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String
    ) async throws -> (HTTPResponse, HTTPBody?) {
        try await transport.send(request, body: body, baseURL: baseURL, operationID: operationID)
    }

    func close() { session.invalidateAndCancel() }
}

/** Reports when the device joins or leaves a network, so routes recheck home. */
@MainActor
final class NetworkMonitor {
    private let monitor = NWPathMonitor()
    private var last: NWPath.Status?
    private var lastInterfaces: [NWInterface.InterfaceType] = []

    /** Whether this connection costs money or the user asked to save data. */
    var metered: Bool { monitor.currentPath.isExpensive || monitor.currentPath.isConstrained }

    func start(onChange: @escaping @MainActor () -> Void) {
        monitor.pathUpdateHandler = { [weak self] path in
            let interfaces = path.availableInterfaces.map(\.type).filter { path.usesInterfaceType($0) }
            Task { @MainActor in
                guard let self else { return }
                defer {
                    self.last = path.status
                    self.lastInterfaces = interfaces
                }
                // The first update only reports the starting network.
                if self.last != nil, self.last != path.status || self.lastInterfaces != interfaces { onChange() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "network-monitor"))
    }
}
