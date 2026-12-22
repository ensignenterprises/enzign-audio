import EnzignCore
import Foundation
import Network

/** A loopback media server that can cut a track off and then refuse requests for a while. */
final class FlakyMediaServer: Tunnels, @unchecked Sendable {
    struct Request { let path: String; let range: String? }
    private struct Bridge: Tunnel {
        let baseURL: URL
        func close() {}
    }

    private let listener: NWListener
    private let queue = DispatchQueue(label: "flaky-media-server")
    private let body: Data
    private let converted: Data?
    private let cutAt: Int?
    private var refusals: Int
    private var cut = false
    private var seen: [Request] = []

    /**
     * Sends [cutAt] bytes of the first full response, then answers [refusals] requests with 502.
     * A request for only the server's conversion gets [converted], when there is one.
     */
    init(body: Data, converted: Data? = nil, cutAt: Int? = nil, refusals: Int = 0) throws {
        self.body = body
        self.converted = converted
        self.cutAt = cutAt
        self.refusals = refusals
        let parameters = NWParameters.tcp
        parameters.requiredInterfaceType = .loopback
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] in self?.accept($0) }
    }

    func start() async throws {
        try await withCheckedThrowingContinuation { (ready: CheckedContinuation<Void, Error>) in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready: ready.resume()
                case let .failed(error): ready.resume(throwing: error)
                case .cancelled: ready.resume(throwing: CancellationError())
                default: return
                }
                listener.stateUpdateHandler = nil
            }
            listener.start(queue: queue)
        }
    }

    func stop() { listener.cancel() }
    var requests: [Request] { queue.sync { seen } }
    var refusalsLeft: Int { queue.sync { refusals } }

    func newDeviceKey() -> String { "synthetic-key" }
    func checkAddress(_: String) throws {}
    func open(address _: String, deviceKey _: String) throws -> Tunnel {
        Bridge(baseURL: URL(string: "http://127.0.0.1:\(listener.port!.rawValue)/secret/")!)
    }

    private func accept(_ connection: NWConnection) {
        connection.start(queue: queue)
        read(connection, Data())
    }

    private func read(_ connection: NWConnection, _ head: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, error in
            guard let self, error == nil else { return connection.cancel() }
            let head = head + (data ?? Data())
            if head.range(of: Data("\r\n\r\n".utf8)) != nil { self.respond(connection, String(decoding: head, as: UTF8.self)) }
            else if done { connection.cancel() } else { self.read(connection, head) }
        }
    }

    private func respond(_ connection: NWConnection, _ head: String) {
        let lines = head.components(separatedBy: "\r\n")
        let range = lines.first { $0.lowercased().hasPrefix("range:") }?.components(separatedBy: "bytes=").last
        let path = lines[0].components(separatedBy: " ")[1]
        seen.append(Request(path: path, range: range))
        let body = path.hasSuffix("formats=mp4:aac") ? converted ?? body : body
        if cut, refusals > 0 {
            refusals -= 1
            return send(connection, Data("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".utf8))
        }
        let bounds = range?.components(separatedBy: "-") ?? []
        let first = min(body.count, bounds.first.flatMap(Int.init) ?? 0)
        let end = min(body.count, bounds.last.flatMap(Int.init).map { $0 + 1 } ?? body.count)
        var header = range == nil ? "HTTP/1.1 200 OK\r\n" : "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes \(first)-\(end - 1)/\(body.count)\r\n"
        header += "Content-Type: audio/flac\r\nAccept-Ranges: bytes\r\nContent-Length: \(end - first)\r\nConnection: close\r\n\r\n"
        var stop = end
        if let cutAt, !cut, end > cutAt {
            cut = true
            stop = max(first, cutAt)
        }
        send(connection, Data(header.utf8) + body[first..<stop])
    }

    private func send(_ connection: NWConnection, _ data: Data) {
        connection.send(content: data, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }
}
