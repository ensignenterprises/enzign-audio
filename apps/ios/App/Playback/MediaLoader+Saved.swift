import EnzignCore
import Foundation

/** Plays what is on this device, and never continues an item with another version of its file. */
extension MediaLoader {
    /** Answers with the next saved piece. Returns false when that has to come from the server. */
    func serve(_ request: MediaRequest) -> Bool {
        guard let version = saved.version(request.owner) else { return false }
        request.describe(contentType: Self.uniformType(version.type), length: version.length, ranges: true)
        let end = min(version.length, request.end ?? version.length)
        guard request.loading.dataRequest != nil, request.offset < end else {
            request.finish()
            return true
        }
        guard let piece = saved.read(version, request.path, from: request.offset) else { return false }
        request.respond(with: piece.prefix(Int(min(Int64(piece.count), end - request.offset))))
        // A turn of the queue for each piece lets AVPlayer cancel once it has enough.
        queue.async { self.start(request, attempts: 0) }
        return true
    }

    func check(_ path: String, tag: String, answer: @escaping (Bool?) -> Void) {
        Task {
            let route = await routes.selector.select()
            queue.async {
                guard let session = self.sessions[route], var request = try? self.routes.mediaRequest(path: path, route: route)
                else { return answer(nil) }
                request.httpMethod = "HEAD"
                request.setValue(tag, forHTTPHeaderField: "If-None-Match")
                // The saved track can play without an answer, so don't wait long.
                request.timeoutInterval = 4
                let url = request.url
                session.dataTask(with: request) { _, response, _ in
                    // Impatience says nothing about the route, so only an answer counts.
                    guard let status = (response as? HTTPURLResponse)?.statusCode else { return answer(nil) }
                    self.routes.mediaFinished(route: route, url: url, status: status)
                    if status < 500, status != 304 { self.dropDownload(path, tag: tag) }
                    answer(status >= 500 ? nil : status == 304)
                }.resume()
            }
        }
    }

    /** Ties a response to what its items already play. False when that is another version of the file. */
    func follow(_ version: TrackVersion?, _ load: Load, whole: Bool) -> Bool {
        load.version = version
        if let request = load.request {
            // The whole file, when the item asked to go on in its own version, is another one.
            let refused = whole && saved.version(request.owner) != nil
            guard saved.follow(refused ? nil : version, request.path, for: request.owner) else { return false }
            if let version { saved.sending(version, load.path) }
            return true
        }
        load.download?.version = version
        load.download?.answered = true
        if let version { saved.sending(version, load.path) }
        // Items that wait for this download must be able to go on in it.
        for request in load.download?.requests ?? [] where !saved.follow(version, load.path, for: request.owner) {
            load.download?.cancel(request.loading)
            changed(request)
        }
        return true
    }

    /** A track that was downloaded ahead of time must not play after the server has another version. */
    private func dropDownload(_ path: String, tag: String) {
        guard let file = downloads[path], file.complete, file.version?.tag == tag else { return }
        _ = remove(file, path: path)
    }

    /** The engine reconnects after this error, and so opens the new file from its start. */
    func changed(_ request: MediaRequest) { request.fail(URLError(.networkConnectionLost)) }
}
