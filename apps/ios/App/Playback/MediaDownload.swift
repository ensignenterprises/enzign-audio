import AVFoundation
import EnzignCore
import Foundation

/**
 * One media response saved to a temporary file: a transcode, whose length is
 * unknown until it ends, or the next track fetched ahead of time. Requests
 * wait here and get their bytes as they arrive once the length is known.
 * After an error, [discard] returns the requests that need another source.
 * Used only on the media loader's queue.
 */
final class MediaDownload {
    let url: URL
    private let handle: FileHandle
    private(set) var contentType = "public.mpeg-4-audio"
    private(set) var length: Int64?
    private(set) var written: Int64 = 0
    private(set) var complete = false
    /** What the server said it sends, or nil for a conversion or before it answered. */
    var version: TrackVersion?
    /** The server has answered, so [version] says what is coming. */
    var answered = false
    private var waiting: [MediaRequest] = []

    init(directory: URL) throws {
        url = directory.appendingPathComponent(UUID().uuidString + ".media")
        FileManager.default.createFile(atPath: url.path, contents: nil)
        handle = try FileHandle(forWritingTo: url)
    }

    /** Those still waiting for bytes. */
    var requests: [MediaRequest] { waiting.filter(\.isActive) }

    var isWanted: Bool { waiting.contains { $0.isActive } }

    /** False when a request starts past the bytes here, such as an index at the end of a file. */
    func accepts(_ request: MediaRequest) -> Bool { complete || length == nil || request.offset <= written }

    func add(_ request: MediaRequest) throws {
        waiting.append(request)
        try serveWaiting()
    }

    func cancel(_ loading: AVAssetResourceLoadingRequest) { waiting.removeAll { $0.loading === loading } }

    func begin(contentType: String, length: Int64?) throws {
        self.contentType = contentType
        self.length = length
        try serveWaiting()
    }

    func append(_ data: Data) throws {
        try handle.write(contentsOf: data)
        written += Int64(data.count)
        try serveWaiting()
    }

    func finish() throws {
        try handle.close()
        complete = true
        length = written
        try serveWaiting()
    }

    /** Deletes the file and returns the requests it still owed bytes. */
    func discard() -> [MediaRequest] {
        try? handle.close()
        try? FileManager.default.removeItem(at: url)
        defer { waiting.removeAll() }
        return waiting.filter(\.isActive)
    }

    private func serveWaiting() throws {
        waiting.removeAll { !$0.isActive }
        guard length != nil else { return }
        for request in waiting where try serve(request) { waiting.removeAll { $0 === request } }
    }

    /** Sends the bytes available so far. Returns true when the request needs nothing more. */
    private func serve(_ request: MediaRequest) throws -> Bool {
        guard let length else { return false }
        request.describe(contentType: contentType, length: length, ranges: true)
        if request.loading.dataRequest != nil {
            let end = min(length, request.end ?? length)
            try send(to: request, until: min(end, written))
            guard request.offset >= end || complete else { return false }
        }
        request.finish()
        return true
    }

    private func send(to request: MediaRequest, until end: Int64) throws {
        guard request.offset < end else { return }
        let reader = try FileHandle(forReadingFrom: url)
        defer { try? reader.close() }
        try reader.seek(toOffset: UInt64(request.offset))
        while request.isActive, request.offset < end {
            let size = Int(min(1 << 20, end - request.offset))
            guard let chunk = try reader.read(upToCount: size), !chunk.isEmpty else { throw URLError(.cannotOpenFile) }
            request.respond(with: chunk)
        }
    }
}
