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
        guard let base = URL(string: bridge.baseURL()), base.scheme == "http", base.host == "127.0.0.1",
              base.path.hasSuffix("/")
        else {
            try? bridge.close()
            throw BridgeError(message: "unexpected bridge address")
        }
        return Bridge(bridge: bridge, baseURL: base)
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
