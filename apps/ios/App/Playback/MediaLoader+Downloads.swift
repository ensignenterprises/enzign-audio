import EnzignCore
import Foundation

/** Responses that go to a file: conversions, and the next track ahead of time. */
extension MediaLoader {
    func attach(_ request: MediaRequest, to file: MediaDownload) {
        // Before the server has answered, the download's response ties its requests to a version.
        if file.answered, !saved.follow(file.version, request.path, for: request.owner) {
            return changed(request)
        }
        do {
            try file.add(request)
        } catch {
            for (task, load) in loads where load.download === file {
                loads[task] = nil
                load.task?.cancel()
            }
            replace(file, path: request.path, attempts: 0, error: error)
        }
    }

    func beginTranscode(_ load: Load, _ request: MediaRequest, type: String) -> Bool {
        if let file = downloads[load.path], file.accepts(request) {
            attach(request, to: file)
            return false
        }
        do {
            let file = try MediaDownload(directory: directory)
            try file.begin(contentType: type, length: nil)
            file.answered = true
            try file.add(request)
            load.download = file
            downloads[load.path] = file
            return true
        } catch {
            request.fail(error)
            return false
        }
    }

    /** Requests waiting on a failed download fetch their own bytes, resuming where they stopped. */
    func replace(_ file: MediaDownload, path: String, attempts: Int, error: Error) {
        for request in remove(file, path: path) { resume(request, attempts: attempts, error: error) }
    }

    func remove(_ file: MediaDownload, path: String) -> [MediaRequest] {
        if downloads[path] === file {
            downloads[path] = nil
            finished.removeAll { $0 == path }
        }
        activityLock.withLock { transcodeActivity[path] = nil }
        return file.discard()
    }
}
