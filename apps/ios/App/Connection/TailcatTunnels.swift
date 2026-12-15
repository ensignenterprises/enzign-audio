import EnzignCore
import Foundation
import Transport

/** The Go bridge in transport/, bound through gomobile (ADR 0015). */
struct TailcatTunnels: Tunnels {
    struct BridgeError: Error {
        let message: String
    }

    func newDeviceKey() -> String {
        TransportNewDeviceKey()
    }

    func checkAddress(_ address: String) throws {
        var error: NSError?
        guard TransportCheckAddress(address, &error), error == nil else {
            throw InvalidPairing("invalid server address")
        }
    }

    func open(address: String, deviceKey: String) throws -> Tunnel {
        var error: NSError?
        guard let bridge = TransportStart(address, deviceKey, &error), error == nil else {
            throw URLError(.cannotConnectToHost, userInfo: [NSUnderlyingErrorKey: error as Any])
        }
        guard let base = Self.bridgeURL(bridge.baseURL()) else {
            try? bridge.close()
            throw BridgeError(message: "unexpected bridge address")
        }
        return Bridge(bridge: bridge, baseURL: base)
    }

    /** The bridge's base URL if it is a loopback HTTP origin with a path ending in a slash. */
    static func bridgeURL(_ text: String) -> URL? {
        // URL.path drops a trailing slash, so check the raw text.
        guard let url = URL(string: text), url.scheme == "http", url.host == "127.0.0.1",
              url.query == nil, url.fragment == nil, text.hasSuffix("/")
        else { return nil }
        return url
    }

    private final class Bridge: Tunnel, @unchecked Sendable {
        private let bridge: TransportBridge
        let baseURL: URL

        init(bridge: TransportBridge, baseURL: URL) {
            self.bridge = bridge
            self.baseURL = baseURL
        }

        func close() {
            try? bridge.close()
        }
    }
}
