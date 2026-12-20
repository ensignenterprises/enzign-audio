import AVFoundation
import EnzignCore
import Foundation
import UniformTypeIdentifiers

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
 * temporary file first and played from there.
 */
final class MediaLoader: NSObject, AVAssetResourceLoaderDelegate, URLSessionDataDelegate, @unchecked Sendable {
    static let scheme = "enzign-media"
    private static let transcodedDirectory: URL = {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("transcoded", isDirectory: true)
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
    private var transcodes: [String: TranscodeFile] = [:]
    private let directory: URL
    private var closed = false
    private let activityLock = NSLock()
    private var transcodeActivity: [String: ContinuousClock.Instant] = [:]

    private final class Load {
        let request: AVAssetResourceLoadingRequest
        let path: String
        let route: Route
        let retried: Bool
        var task: URLSessionDataTask?
        var skip: Int64 = 0
        /** Bytes still owed to a bounded data request; nil when it wants everything to the end. */
        var remaining: Int64?
        var delivered = false
        var transcode: TranscodeFile?

        init(request: AVAssetResourceLoadingRequest, path: String, route: Route, retried: Bool) {
            self.request = request
            self.path = path
            self.route = route
            self.retried = retried
        }
    }

    private final class TranscodeFile {
        let url: URL
        let handle: FileHandle
        var contentType = "public.mpeg-4-audio"
        var complete = false
        var waiting: [AVAssetResourceLoadingRequest] = []

        init(url: URL) throws {
            FileManager.default.createFile(atPath: url.path, contents: nil)
            self.url = url
            handle = try FileHandle(forWritingTo: url)
        }
    }

    init(routes: ServerRoutes) {
        self.routes = routes
        trust = PinnedTrust(server: routes.home)
        directory = Self.transcodedDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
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
            self.transcodes.values.filter { !$0.complete }.forEach { try? $0.handle.close() }
            self.transcodes.removeAll()
            self.activityLock.withLock { self.transcodeActivity.removeAll() }
            try? FileManager.default.removeItem(at: self.directory)
        }
    }

    func isReceivingTranscode(_ path: String) -> Bool {
        activityLock.withLock {
            transcodeActivity[path].map { $0.duration(to: ContinuousClock().now) < .seconds(25) } ?? false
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
        start(loadingRequest, path: path, retried: false)
        return true
    }

    func resourceLoader(_: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        for file in transcodes.values {
            file.waiting.removeAll { $0 === loadingRequest }
        }
        for (key, load) in loads {
            if let file = load.transcode {
                guard file.waiting.allSatisfy({ $0.isCancelled || $0.isFinished }) else { continue }
                finishTranscode(load, error: URLError(.cancelled))
            } else if load.request !== loadingRequest { continue }
            loads[key] = nil
            load.task?.cancel()
        }
    }

    private func start(_ request: AVAssetResourceLoadingRequest, path: String, retried: Bool) {
        guard !closed, !request.isCancelled, !request.isFinished else { return }
        if let file = transcodes[path] {
            if file.complete { serve(request, from: file) } else { file.waiting.append(request) }
            return
        }
        Task {
            let route = await routes.selector.select()
            queue.async { self.begin(request, path: path, route: route, retried: retried) }
        }
    }

    private func begin(_ request: AVAssetResourceLoadingRequest, path: String, route: Route, retried: Bool) {
        guard !closed, !request.isCancelled, !request.isFinished else { return }
        if let file = transcodes[path] {
            if file.complete { serve(request, from: file) } else { file.waiting.append(request) }
            return
        }
        var urlRequest: URLRequest
        do {
            urlRequest = try routes.mediaRequest(path: path, route: route)
        } catch {
            request.finishLoading(with: error)
            return
        }
        let offset = request.dataRequest?.requestedOffset ?? 0
        if let data = request.dataRequest, !data.requestsAllDataToEndOfResource {
            urlRequest.setValue("bytes=\(offset)-\(offset + Int64(data.requestedLength) - 1)", forHTTPHeaderField: "Range")
        } else {
            urlRequest.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
        }
        guard let session = sessions[route] else { return }
        let task = session.dataTask(with: urlRequest)
        let load = Load(request: request, path: path, route: route, retried: retried)
        load.task = task
        if let data = request.dataRequest, !data.requestsAllDataToEndOfResource {
            load.remaining = Int64(data.requestedLength)
        }
        loads[ObjectIdentifier(task)] = load
        task.resume()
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
            load.request.finishLoading(with: MediaHTTPError(errorCode: http.statusCode))
            return completionHandler(.cancel)
        }
        let type = Self.uniformType(http.mimeType)
        let total = Self.totalLength(http)
        if http.statusCode == 200, total == nil {
            if beginTranscode(load, type: type) { return completionHandler(.allow) }
            loads[ObjectIdentifier(dataTask)] = nil
            return completionHandler(.cancel)
        }
        if let info = load.request.contentInformationRequest {
            info.contentType = type
            info.contentLength = total ?? 0
            info.isByteRangeAccessSupported = http.statusCode == 206
                || (http.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased().contains("bytes") ?? false)
        }
        // A full response to a range request starts at byte 0.
        if http.statusCode == 200 { load.skip = load.request.dataRequest?.requestedOffset ?? 0 }
        completionHandler(.allow)
    }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let load = loads[ObjectIdentifier(dataTask)] else { return }
        load.delivered = true
        if let file = load.transcode {
            do {
                try file.handle.write(contentsOf: data)
                activityLock.withLock { transcodeActivity[load.path] = ContinuousClock().now }
            } catch {
                loads[ObjectIdentifier(dataTask)] = nil
                finishTranscode(load, error: error)
                dataTask.cancel()
            }
            return
        }
        var chunk = data
        if load.skip > 0 {
            let dropped = min(Int64(chunk.count), load.skip)
            chunk = chunk.dropFirst(Int(dropped))
            load.skip -= dropped
        }
        if let remaining = load.remaining, Int64(chunk.count) > remaining {
            chunk = chunk.prefix(Int(remaining))
        }
        if !chunk.isEmpty { load.request.dataRequest?.respond(with: chunk) }
        load.remaining = load.remaining.map { $0 - Int64(chunk.count) }
        // A server that ignored the range keeps sending; stop once the request has its bytes.
        if load.remaining == 0 {
            loads[ObjectIdentifier(dataTask)] = nil
            dataTask.cancel()
            load.request.finishLoading()
        }
    }

    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let load = loads.removeValue(forKey: ObjectIdentifier(task)) else { return }
        if load.transcode != nil {
            if error != nil { routes.mediaFinished(route: load.route, url: task.originalRequest?.url, status: nil) }
            finishTranscode(load, error: error)
            return
        }
        guard let error else { return load.request.finishLoading() }
        // Loads AVFoundation cancelled were removed above, so this failure is real, including a
        // refused TLS pin, which URLSession reports as cancelled.
        guard !load.request.isCancelled else { return }
        routes.mediaFinished(route: load.route, url: task.originalRequest?.url, status: nil)
        // Retry once on whichever route the selector now picks, unless bytes already went out.
        if !load.retried, !load.delivered {
            start(load.request, path: load.path, retried: true)
        } else {
            load.request.finishLoading(with: error)
        }
    }

    // MARK: Transcoded files

    private func beginTranscode(_ load: Load, type: String) -> Bool {
        if let file = transcodes[load.path] {
            if file.complete { serve(load.request, from: file) } else { file.waiting.append(load.request) }
            return false
        }
        let name = UUID().uuidString + ".mp4"
        guard let file = try? TranscodeFile(url: directory.appendingPathComponent(name)) else {
            load.request.finishLoading(with: URLError(.cannotCreateFile))
            return false
        }
        file.contentType = type
        file.waiting = [load.request]
        load.transcode = file
        transcodes[load.path] = file
        return true
    }

    private func finishTranscode(_ load: Load, error: Error?) {
        guard let file = load.transcode else { return }
        try? file.handle.close()
        activityLock.withLock { transcodeActivity[load.path] = nil }
        file.complete = error == nil
        if error != nil {
            transcodes[load.path] = nil
            try? FileManager.default.removeItem(at: file.url)
        }
        for request in file.waiting where !request.isCancelled && !request.isFinished {
            if let error { request.finishLoading(with: error) } else { serve(request, from: file) }
        }
        file.waiting.removeAll()
    }

    private func serve(_ request: AVAssetResourceLoadingRequest, from file: TranscodeFile) {
        guard !request.isCancelled, !request.isFinished else { return }
        do {
            let reader = try FileHandle(forReadingFrom: file.url)
            defer { try? reader.close() }
            let length = try Int64(reader.seekToEnd())
            if let info = request.contentInformationRequest {
                info.contentType = file.contentType
                info.contentLength = length
                info.isByteRangeAccessSupported = true
            }
            if let data = request.dataRequest {
                var offset = data.requestedOffset
                let end = data.requestsAllDataToEndOfResource ? length : min(length, offset + Int64(data.requestedLength))
                try reader.seek(toOffset: UInt64(offset))
                while offset < end {
                    let size = Int(min(1 << 20, end - offset))
                    guard let chunk = try reader.read(upToCount: size), !chunk.isEmpty else { break }
                    data.respond(with: chunk)
                    offset += Int64(chunk.count)
                }
            }
            request.finishLoading()
        } catch {
            request.finishLoading(with: error)
        }
    }

    // MARK: Headers

    private static func totalLength(_ response: HTTPURLResponse) -> Int64? {
        if let range = response.value(forHTTPHeaderField: "Content-Range"),
           let slash = range.lastIndex(of: "/"), let total = Int64(range[range.index(after: slash)...]) {
            return total
        }
        if response.statusCode == 200, response.expectedContentLength > 0 { return response.expectedContentLength }
        return nil
    }

    static func uniformType(_ mime: String?) -> String {
        switch mime?.lowercased() {
        case "audio/mpeg", "audio/mp3": "public.mp3"
        case "audio/mp4", "audio/x-m4a", "audio/m4a": "public.mpeg-4-audio"
        case "audio/aac": "public.aac-audio"
        case "audio/flac", "audio/x-flac": "org.xiph.flac"
        case "audio/wav", "audio/x-wav", "audio/wave": "com.microsoft.waveform-audio"
        case "audio/aiff", "audio/x-aiff": "public.aiff-audio"
        case "audio/x-caf": "com.apple.coreaudio-format"
        case "video/quicktime": "com.apple.quicktime-movie"
        case let other?: UTType(mimeType: other)?.identifier ?? "public.audio"
        case nil: "public.audio"
        }
    }
}
