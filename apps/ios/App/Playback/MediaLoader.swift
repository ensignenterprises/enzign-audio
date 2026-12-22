import AVFoundation
import EnzignCore
import Foundation

struct MediaHTTPError: CustomNSError {
    static let errorDomain = "com.ensignenterprises.audio.media-http"
    let errorCode: Int
}

/**
 * Feeds AVPlayer from the paired server through the connection's routes, so
 * media gets the same pinned TLS, bearer credential and home-or-away choice
 * as API calls (ADR 0015). AVPlayer asks for byte ranges of an
 * enzign-media: URL; this loader fetches them with URLSession.
 *
 * The server streams a transcoded file without a length or byte ranges.
 * AVFoundation needs a length, so a transcoded file is downloaded to a
 * temporary file first and played from there. The next track is downloaded
 * the same way while the current one plays.
 *
 * AVPlayer reports an MP3, FLAC or ADTS track as played to its end when its
 * requests keep failing, so a dropped request resumes here first, and
 * [failure] tells the engine when an end was really an interruption.
 */
final class MediaLoader: NSObject, AVAssetResourceLoaderDelegate, URLSessionDataDelegate, @unchecked Sendable {
    static let scheme = "enzign-media"
    private static let downloadDirectory: URL = {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("media", isDirectory: true)
        // Clear leftovers from a previous run. Connections in this run get separate subdirectories.
        try? FileManager.default.removeItem(at: directory)
        return directory
    }()

    /** All state below is touched only on this queue. */
    let queue = DispatchQueue(label: "com.ensignenterprises.audio.media")
    private let routes: ServerRoutes
    private let trust: PinnedTrust
    private var sessions: [Route: URLSession] = [:]
    private var loads: [ObjectIdentifier: Load] = [:]
    private var downloads: [String: MediaDownload] = [:]
    /** Completed downloads, oldest first. */
    private var finished: [String] = []
    private let directory: URL
    private var closed = false
    private let activityLock = NSLock()
    private var transcodeActivity: [String: ContinuousClock.Instant] = [:]
    private var failures: [String: Error] = [:]

    private static let resumeDelays: [Double] = [0, 1, 2, 4]
    private static let keptDownloads = 4
    private static let prefetchLimit: Int64 = 100 << 20

    private final class Load {
        /** Nil for a track fetched ahead of time. */
        let request: AVAssetResourceLoadingRequest?
        let path: String
        let route: Route
        /** Tries so far without receiving anything. */
        let attempts: Int
        var task: URLSessionDataTask?
        var skip: Int64 = 0
        /** Bytes still owed to a bounded data request; nil when it wants everything to the end. */
        var remaining: Int64?
        var delivered = false
        var download: MediaDownload?

        init(request: AVAssetResourceLoadingRequest?, path: String, route: Route, attempts: Int) {
            self.request = request
            self.path = path
            self.route = route
            self.attempts = attempts
        }
    }

    init(routes: ServerRoutes) {
        self.routes = routes
        trust = PinnedTrust(server: routes.home)
        directory = Self.downloadDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        super.init()
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let delegateQueue = OperationQueue()
        delegateQueue.underlyingQueue = queue
        delegateQueue.maxConcurrentOperationCount = 1
        for route in [Route.home, .away] {
            sessions[route] = URLSession(configuration: .enzign(timeout: 30), delegate: self, delegateQueue: delegateQueue)
        }
    }

    /** The URL AVPlayer loads for a server-relative media path. */
    static func url(for mediaPath: String) -> URL? {
        URL(string: scheme + "://media" + mediaPath)
    }

    func close() {
        queue.async {
            self.closed = true
            self.loads.values.forEach { $0.task?.cancel() }
            self.loads.removeAll()
            self.sessions.values.forEach { $0.invalidateAndCancel() }
            self.sessions.removeAll()
            self.downloads.values.forEach { _ = $0.discard() }
            self.downloads.removeAll()
            self.activityLock.withLock {
                self.transcodeActivity.removeAll()
                self.failures.removeAll()
            }
            try? FileManager.default.removeItem(at: self.directory)
        }
    }

    func isReceivingTranscode(_ path: String) -> Bool {
        activityLock.withLock {
            transcodeActivity[path].map { $0.duration(to: ContinuousClock().now) < .seconds(25) } ?? false
        }
    }

    /** Why [path] stopped loading, until bytes arrive for it again. */
    func failure(_ path: String) -> Error? { activityLock.withLock { failures[path] } }

    /** Downloads the next track, replacing an unfinished download the player no longer wants. */
    func prefetch(_ path: String) {
        queue.async {
            guard !self.closed, self.downloads[path] == nil, let file = try? MediaDownload(directory: self.directory) else { return }
            for (task, load) in self.loads where load.request == nil && load.download?.isWanted == false {
                self.loads[task] = nil
                self.drop(load)
                load.task?.cancel()
            }
            self.downloads[path] = file
            Task {
                let route = await self.routes.selector.select()
                self.queue.async { self.beginPrefetch(path, file: file, route: route) }
            }
        }
    }

    // MARK: AVAssetResourceLoaderDelegate

    func resourceLoader(
        _: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest
    ) -> Bool {
        guard let url = loadingRequest.request.url, url.scheme == Self.scheme, url.host == "media",
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        else { return false }
        let path = parts.percentEncodedPath + (parts.percentEncodedQuery.map { "?" + $0 } ?? "")
        start(loadingRequest, path: path, attempts: 0)
        return true
    }

    func resourceLoader(_: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        downloads.values.forEach { $0.cancel(loadingRequest) }
        for (task, load) in loads {
            guard let request = load.request else { continue }
            if let file = load.download {
                guard !file.isWanted else { continue }
                drop(load)
            } else if request !== loadingRequest { continue }
            loads[task] = nil
            load.task?.cancel()
        }
    }

    private func start(_ request: AVAssetResourceLoadingRequest, path: String, attempts: Int) {
        guard !closed, !request.isCancelled, !request.isFinished else { return }
        if let file = downloads[path], file.accepts(request) { return serve(request, path: path, from: file) }
        Task {
            let route = await routes.selector.select()
            queue.async { self.begin(request, path: path, route: route, attempts: attempts) }
        }
    }

    private func begin(_ request: AVAssetResourceLoadingRequest, path: String, route: Route, attempts: Int) {
        guard !closed, !request.isCancelled, !request.isFinished else { return }
        if let file = downloads[path], file.accepts(request) { return serve(request, path: path, from: file) }
        var urlRequest: URLRequest
        do {
            urlRequest = try routes.mediaRequest(path: path, route: route)
        } catch {
            return resume(request, path: path, attempts: attempts, error: error)
        }
        guard let session = sessions[route] else { return }
        let load = Load(request: request, path: path, route: route, attempts: attempts)
        // A resumed request continues after the bytes AVPlayer already has.
        let offset = request.dataRequest?.currentOffset ?? 0
        load.skip = offset
        if let data = request.dataRequest, !data.requestsAllDataToEndOfResource {
            let end = data.requestedOffset + Int64(data.requestedLength)
            guard offset < end else { return request.finishLoading() }
            load.remaining = end - offset
            urlRequest.setValue("bytes=\(offset)-\(end - 1)", forHTTPHeaderField: "Range")
        } else {
            urlRequest.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
        }
        run(load, urlRequest, in: session)
    }

    private func beginPrefetch(_ path: String, file: MediaDownload, route: Route) {
        guard !closed, downloads[path] === file else { return }
        let load = Load(request: nil, path: path, route: route, attempts: 0)
        load.download = file
        guard let session = sessions[route], let urlRequest = try? routes.mediaRequest(path: path, route: route) else {
            return failDownload(load, error: URLError(.cannotConnectToHost))
        }
        run(load, urlRequest, in: session)
    }

    private func run(_ load: Load, _ request: URLRequest, in session: URLSession) {
        let task = session.dataTask(with: request)
        loads[ObjectIdentifier(task)] = load
        load.task = task
        task.resume()
    }

    /** Tries a dropped request again. AVPlayer sees the error only once the tries run out. */
    private func resume(_ request: AVAssetResourceLoadingRequest, path: String, attempts: Int, error: Error) {
        guard !closed, !request.isCancelled, !request.isFinished else { return }
        // URLSession reports a refused TLS pin as cancelled. Another route may work, but waiting won't help.
        let tries = (error as? URLError)?.code == .cancelled ? 1 : Self.resumeDelays.count
        guard Self.isTransient(error), attempts < tries else {
            activityLock.withLock { failures[path] = error }
            return request.finishLoading(with: error)
        }
        queue.asyncAfter(deadline: .now() + Self.resumeDelays[attempts]) {
            self.start(request, path: path, attempts: attempts + 1)
        }
    }

    private static func isTransient(_ error: Error) -> Bool {
        guard let status = (error as? MediaHTTPError)?.errorCode else { return true }
        return status == 408 || status == 429 || (500...599).contains(status)
    }

    // MARK: URLSessionDataDelegate

    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        trust.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    func urlSession(
        _: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let load = loads[ObjectIdentifier(dataTask)], let http = response as? HTTPURLResponse else {
            return completionHandler(.cancel)
        }
        routes.mediaFinished(route: load.route, url: dataTask.originalRequest?.url, status: http.statusCode)
        guard http.statusCode == 200 || http.statusCode == 206 else {
            loads[ObjectIdentifier(dataTask)] = nil
            completionHandler(.cancel)
            return stopped(load, error: MediaHTTPError(errorCode: http.statusCode))
        }
        let type = Self.uniformType(http.mimeType)
        let total = Self.totalLength(http)
        guard let request = load.request else {
            // AVPlayer streams a very large file in parts instead.
            guard total ?? 0 <= Self.prefetchLimit else {
                loads[ObjectIdentifier(dataTask)] = nil
                completionHandler(.cancel)
                return failDownload(load, error: URLError(.dataLengthExceedsMaximum))
            }
            load.download?.begin(contentType: type, length: total)
            return completionHandler(.allow)
        }
        if http.statusCode == 200, total == nil {
            if beginTranscode(load, request, type: type) { return completionHandler(.allow) }
            loads[ObjectIdentifier(dataTask)] = nil
            return completionHandler(.cancel)
        }
        if let info = request.contentInformationRequest {
            info.contentType = type
            info.contentLength = total ?? 0
            info.isByteRangeAccessSupported = http.statusCode == 206
                || (http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased().contains("bytes") ?? false)
        }
        // Only a full response to a range request starts at byte 0.
        if http.statusCode == 206 { load.skip = 0 }
        completionHandler(.allow)
    }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let load = loads[ObjectIdentifier(dataTask)] else { return }
        load.delivered = true
        activityLock.withLock {
            failures[load.path] = nil
            if load.download?.length == nil, load.download != nil { transcodeActivity[load.path] = ContinuousClock().now }
        }
        if let file = load.download {
            do {
                try file.append(data)
            } catch {
                loads[ObjectIdentifier(dataTask)] = nil
                failDownload(load, error: error)
                dataTask.cancel()
            }
            return
        }
        guard let request = load.request else { return }
        var chunk = data
        if load.skip > 0 {
            let dropped = min(Int64(chunk.count), load.skip)
            chunk = chunk.dropFirst(Int(dropped))
            load.skip -= dropped
        }
        if let remaining = load.remaining, Int64(chunk.count) > remaining {
            chunk = chunk.prefix(Int(remaining))
        }
        if !chunk.isEmpty { request.dataRequest?.respond(with: chunk) }
        load.remaining = load.remaining.map { $0 - Int64(chunk.count) }
        // A server that ignored the range keeps sending; stop once the request has its bytes.
        if load.remaining == 0 {
            loads[ObjectIdentifier(dataTask)] = nil
            dataTask.cancel()
            request.finishLoading()
        }
    }

    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let load = loads.removeValue(forKey: ObjectIdentifier(task)) else { return }
        guard let error else {
            guard let file = load.download else {
                load.request?.finishLoading()
                return
            }
            file.finish()
            activityLock.withLock { transcodeActivity[load.path] = nil }
            finished.append(load.path)
            if finished.count > Self.keptDownloads { _ = downloads.removeValue(forKey: finished.removeFirst())?.discard() }
            return
        }
        // Loads AVFoundation cancelled were removed above, so this failure is real.
        routes.mediaFinished(route: load.route, url: task.originalRequest?.url, status: nil)
        stopped(load, error: error)
    }

    private func stopped(_ load: Load, error: Error) {
        if load.download != nil { return failDownload(load, error: error) }
        guard let request = load.request else { return }
        resume(request, path: load.path, attempts: load.delivered ? 0 : load.attempts, error: error)
    }

    // MARK: Downloads

    private func serve(_ request: AVAssetResourceLoadingRequest, path: String, from file: MediaDownload) {
        if file.complete { activityLock.withLock { failures[path] = nil } }
        file.add(request)
    }

    private func beginTranscode(_ load: Load, _ request: AVAssetResourceLoadingRequest, type: String) -> Bool {
        if let file = downloads[load.path], file.accepts(request) {
            serve(request, path: load.path, from: file)
            return false
        }
        guard let file = try? MediaDownload(directory: directory) else {
            request.finishLoading(with: URLError(.cannotCreateFile))
            return false
        }
        file.begin(contentType: type, length: nil)
        file.add(request)
        load.download = file
        downloads[load.path] = file
        return true
    }

    /** Requests waiting on a failed download fall back to their own, resuming where they stopped. */
    private func failDownload(_ load: Load, error: Error) {
        for request in drop(load) {
            resume(request, path: load.path, attempts: load.request == nil ? 0 : load.attempts, error: error)
        }
    }

    @discardableResult
    private func drop(_ load: Load) -> [AVAssetResourceLoadingRequest] {
        guard let file = load.download else { return [] }
        if downloads[load.path] === file { downloads[load.path] = nil }
        activityLock.withLock { transcodeActivity[load.path] = nil }
        return file.discard()
    }
}
