import EnzignCore
import Foundation

/** Downloads audio over the connection's routes, with the same pinned TLS and credential as playback. */
struct AudioFetcher: AudioFetching {
    let routes: ServerRoutes

    func fetch(_ download: UnfinishedDownload, received: @escaping @Sendable (Int64) -> Void) async -> Fetched {
        let route = await routes.selector.select()
        guard var request = try? routes.mediaRequest(path: download.track.path, route: route, original: true) else { return .offline }
        for (name, value) in download.headers { request.setValue(value, forHTTPHeaderField: name) }
        let transfer = AudioTransfer(download: download, trust: PinnedTrust(server: routes.home), received: received) {
            [routes, url = request.url] status in routes.mediaFinished(route: route, url: url, status: status)
        }
        let session = URLSession(configuration: .enzign(timeout: 30), delegate: transfer, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let task = session.dataTask(with: request)
        return await withTaskCancellationHandler {
            await withCheckedContinuation { transfer.run(task, $0) }
        } onCancel: {
            task.cancel()
        }
    }
}

/** One download's response. URLSession calls a session's delegate one call at a time. */
private final class AudioTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let download: UnfinishedDownload
    private let trust: PinnedTrust
    private let received: @Sendable (Int64) -> Void
    private let answered: @Sendable (Int?) -> Void
    private var outcome: Fetched?
    private var reported = Date.distantPast
    /** A task cancelled early can end before anyone waits for its result. */
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Fetched, Never>?
    private var result: Fetched?

    init(
        download: UnfinishedDownload, trust: PinnedTrust,
        received: @escaping @Sendable (Int64) -> Void, answered: @escaping @Sendable (Int?) -> Void
    ) {
        self.download = download
        self.trust = trust
        self.received = received
        self.answered = answered
    }

    func run(_ task: URLSessionDataTask, _ continuation: CheckedContinuation<Fetched, Never>) {
        let ended = lock.withLock {
            if result == nil { self.continuation = continuation }
            return result
        }
        if let ended { continuation.resume(returning: ended) } else { task.resume() }
    }

    private func end(_ outcome: Fetched) {
        let waiting = lock.withLock {
            defer { continuation = nil }
            result = outcome
            return continuation
        }
        waiting?.resume(returning: outcome)
    }

    func urlSession(
        _ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        trust.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
    }

    func urlSession(
        _: URLSession, task _: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse,
        newRequest _: URLRequest, completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    func urlSession(
        _: URLSession, dataTask _: URLSessionDataTask, didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let http = response as? HTTPURLResponse else { return completionHandler(.cancel) }
        answered(http.statusCode)
        outcome = download.begin(AudioAnswer(
            status: http.statusCode, tag: http.value(forHTTPHeaderField: "ETag"), type: http.mimeType,
            contentRange: http.value(forHTTPHeaderField: "Content-Range"),
            length: http.expectedContentLength >= 0 ? http.expectedContentLength : nil
        ))
        completionHandler(outcome == nil ? .allow : .cancel)
    }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard outcome == nil else { return }
        do {
            try download.append(data)
        } catch {
            outcome = download.interrupted()
            dataTask.cancel()
        }
        // The page needs a few updates a second, not one for every packet.
        guard Date().timeIntervalSince(reported) > 0.3 else { return }
        reported = Date()
        received(download.written)
    }

    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if error != nil, outcome == nil, (error as? URLError)?.code != .cancelled { answered(nil) }
        end(outcome ?? (error == nil ? download.finish() : download.interrupted()))
    }
}
