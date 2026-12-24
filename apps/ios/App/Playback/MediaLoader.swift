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
 * [failures] tells the engine when an end was really an interruption.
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
    let routes: ServerRoutes
    private let trust: PinnedTrust
    var sessions: [Route: URLSession] = [:]
    var loads: [ObjectIdentifier: Load] = [:]
    var downloads: [String: MediaDownload] = [:]
    /** Completed downloads, oldest first. */
    var finished: [String] = []
    /** The playing track and the next one, the only ones worth downloading whole. */
    private var wanted: Set<String> = []
    let directory: URL
    private var closed = false
    let activityLock = NSLock()
    var transcodeActivity: [String: ContinuousClock.Instant] = [:]
    let failures = MediaFailures()
    let saved: SavedTracks

    private static let resumeDelays: [Double] = [0, 1, 2, 4]
    private static let keptDownloads = 4
    private static let prefetchLimit: Int64 = 100 << 20

    final class Load {
        /** Nil for a track fetched ahead of time. */
        let request: MediaRequest?
        let path: String
        let route: Route
        /** Tries so far without receiving anything. */
        let attempts: Int
        var task: URLSessionDataTask?
        var skip: Int64 = 0
        /** Bytes still owed to a bounded data request; nil when it wants everything to the end. */
        var remaining: Int64?
        /** The server sends only the bytes that were asked for. */
        var ranged = false
        var delivered = false
        var download: MediaDownload?
        /** The version of the file that this response comes from. */
        var version: TrackVersion?

        init(request: MediaRequest?, path: String, route: Route, attempts: Int) {
            self.request = request
            self.path = path
            self.route = route
            self.attempts = attempts
        }
    }

    /** [savedAudio] is what played before, or nil for the library inside this app. */
    init(routes: ServerRoutes, savedAudio: SavedAudio? = nil) {
        self.routes = routes
        saved = SavedTracks(savedAudio)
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
            self.activityLock.withLock { self.transcodeActivity.removeAll() }
            try? FileManager.default.removeItem(at: self.directory)
        }
    }

    func isReceivingTranscode(_ path: String) -> Bool {
        activityLock.withLock {
            transcodeActivity[path].map { $0.duration(to: ContinuousClock().now) < .seconds(25) } ?? false
        }
    }

    /** Downloads the next track, or nothing, and stops others except the one [playing]. */
    func prefetch(_ path: String?, playing: String?) {
        queue.async {
            guard !self.closed else { return }
            self.wanted = Set([path, playing].compactMap { $0 })
            self.cancelUnwanted()
            if let path { self.download(path) }
        }
    }

    private func download(_ path: String) {
        guard !closed, wanted.contains(path), downloads[path] == nil else { return }
        saved.isMostlySaved(path, check: check) { enough in
            // An item fetches the few missing pieces by itself.
            if !enough { self.downloadWhole(path) }
        }
    }

    private func downloadWhole(_ path: String) {
        guard !closed, wanted.contains(path), downloads[path] == nil,
              let file = try? MediaDownload(directory: directory) else { return }
        downloads[path] = file
        Task {
            let route = await self.routes.selector.select()
            self.queue.async { self.beginPrefetch(path, file: file, route: route) }
        }
    }

    private func cancelUnwanted() {
        for (task, load) in loads {
            guard let file = load.download, !file.isWanted, load.request != nil || !wanted.contains(load.path) else { continue }
            loads[task] = nil
            _ = remove(file, path: load.path)
            load.task?.cancel()
        }
    }

    // MARK: AVAssetResourceLoaderDelegate

    func resourceLoader(
        _ owner: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest
    ) -> Bool {
        guard let url = loadingRequest.request.url, url.scheme == Self.scheme, url.host == "media",
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        else { return false }
        let path = parts.percentEncodedPath + (parts.percentEncodedQuery.map { "?" + $0 } ?? "")
        start(MediaRequest(loadingRequest, path: path, owner: owner, failures: failures), attempts: 0)
        return true
    }

    func resourceLoader(_: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        downloads.values.forEach { $0.cancel(loadingRequest) }
        for (task, load) in loads where load.download == nil && load.request?.loading === loadingRequest {
            loads[task] = nil
            load.task?.cancel()
        }
        cancelUnwanted()
    }

    func start(_ request: MediaRequest, attempts: Int) {
        guard !closed, request.isActive else { return }
        if saved.confirm(request.path, for: request.owner, check: check, then: { self.start(request, attempts: attempts) }) { return }
        if case .changed = saved.opened(request.owner) { return changed(request) }
        if serve(request) { return }
        if let file = downloads[request.path], file.accepts(request) { return attach(request, to: file) }
        Task {
            let route = await routes.selector.select()
            queue.async { self.begin(request, route: route, attempts: attempts) }
        }
    }

    private func begin(_ request: MediaRequest, route: Route, attempts: Int) {
        guard !closed, request.isActive else { return }
        if let file = downloads[request.path], file.accepts(request) { return attach(request, to: file) }
        var urlRequest: URLRequest
        do {
            urlRequest = try routes.mediaRequest(path: request.path, route: route)
        } catch {
            return resume(request, attempts: attempts, error: error)
        }
        guard let session = sessions[route] else { return }
        let load = Load(request: request, path: request.path, route: route, attempts: attempts)
        let offset = request.offset
        load.skip = offset
        let version = saved.version(request.owner)
        // Everything after the first bytes must come from the same version of the file.
        if let tag = version?.tag, !tag.isEmpty { urlRequest.setValue(tag, forHTTPHeaderField: "If-Range") }
        if let end = version.map({ saved.end($0, request.path, from: offset, wanted: request.end) }) ?? request.end {
            guard offset < end else { return request.finish() }
            load.remaining = end - offset
            urlRequest.setValue("bytes=\(offset)-\(end - 1)", forHTTPHeaderField: "Range")
        } else {
            urlRequest.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
        }
        run(load, urlRequest, in: session)
    }

    private func beginPrefetch(_ path: String, file: MediaDownload, route: Route) {
        guard !closed, downloads[path] === file else { return }
        // The queue may have changed while the route was chosen.
        guard wanted.contains(path) || file.isWanted else {
            _ = remove(file, path: path)
            return
        }
        guard let session = sessions[route], let urlRequest = try? routes.mediaRequest(path: path, route: route) else {
            return replace(file, path: path, attempts: 0, error: URLError(.cannotConnectToHost))
        }
        let load = Load(request: nil, path: path, route: route, attempts: 0)
        load.download = file
        run(load, urlRequest, in: session)
    }

    private func run(_ load: Load, _ request: URLRequest, in session: URLSession) {
        let task = session.dataTask(with: request)
        loads[ObjectIdentifier(task)] = load
        load.task = task
        task.resume()
    }

    /** Tries a dropped request again. AVPlayer sees the error only once the tries run out. */
    func resume(_ request: MediaRequest, attempts: Int, error: Error) {
        guard !closed, request.isActive else { return }
        // URLSession reports a refused TLS pin as cancelled. Another route may work, but waiting won't help.
        let tries = (error as? URLError)?.code == .cancelled ? 1 : Self.resumeDelays.count
        guard Self.isTransient(error), attempts < tries else { return request.fail(error) }
        queue.asyncAfter(deadline: .now() + Self.resumeDelays[attempts]) {
            self.start(request, attempts: attempts + 1)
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
        guard follow(Self.version(http), load, whole: http.statusCode == 200) else {
            loads[ObjectIdentifier(dataTask)] = nil
            completionHandler(.cancel)
            if let request = load.request { changed(request) }
            return
        }
        guard let request = load.request else {
            do {
                // AVPlayer streams a very large file in parts instead.
                if let total, total > Self.prefetchLimit { throw URLError(.dataLengthExceedsMaximum) }
                try load.download?.begin(contentType: type, length: total)
                return completionHandler(.allow)
            } catch {
                loads[ObjectIdentifier(dataTask)] = nil
                completionHandler(.cancel)
                return stopped(load, error: error)
            }
        }
        if http.statusCode == 200, total == nil {
            if beginTranscode(load, request, type: type) { return completionHandler(.allow) }
            loads[ObjectIdentifier(dataTask)] = nil
            return completionHandler(.cancel)
        }
        request.describe(
            contentType: type, length: total ?? 0,
            ranges: http.statusCode == 206
                || (http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased().contains("bytes") ?? false)
        )
        // Only a full response to a range request starts at byte 0.
        if http.statusCode == 206 {
            load.skip = 0
            load.ranged = true
        }
        completionHandler(.allow)
    }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let load = loads[ObjectIdentifier(dataTask)] else { return }
        if let file = load.download {
            saved.received(data, at: file.written, of: load.version, load.path)
            if file.length == nil { activityLock.withLock { transcodeActivity[load.path] = ContinuousClock().now } }
            do {
                try file.append(data)
            } catch {
                loads[ObjectIdentifier(dataTask)] = nil
                stopped(load, error: error)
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
        if !chunk.isEmpty { load.delivered = true }
        saved.received(chunk, at: request.offset, of: load.version, load.path)
        request.respond(with: chunk)
        load.remaining = load.remaining.map { $0 - Int64(chunk.count) }
        if load.remaining == 0 {
            loads[ObjectIdentifier(dataTask)] = nil
            // A server that ignored the range keeps sending. Otherwise the connection can be used again.
            if !load.ranged { dataTask.cancel() }
            // What follows may be saved already.
            if load.version != nil { start(request, attempts: 0) } else { request.finish() }
        }
    }

    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let load = loads.removeValue(forKey: ObjectIdentifier(task)) else { return }
        guard let error else {
            guard let file = load.download else {
                load.request?.finish()
                return
            }
            activityLock.withLock { transcodeActivity[load.path] = nil }
            do { try file.finish() } catch { return stopped(load, error: error) }
            finished.append(load.path)
            if finished.count > Self.keptDownloads { _ = downloads.removeValue(forKey: finished.removeFirst())?.discard() }
            return
        }
        // Loads AVFoundation cancelled were removed above, so this failure is real.
        routes.mediaFinished(route: load.route, url: task.originalRequest?.url, status: nil)
        stopped(load, error: error)
    }

    private func stopped(_ load: Load, error: Error) {
        if let file = load.download {
            replace(file, path: load.path, attempts: load.attempts, error: error)
        } else if let request = load.request {
            resume(request, attempts: load.delivered ? 0 : load.attempts, error: error)
        }
    }
}
