import AVFoundation
import Foundation

/**
 * One media response saved to a temporary file: a transcode, whose length is
 * unknown until it ends, or the next track fetched ahead of time. Requests
 * wait here and get their bytes as they arrive once the length is known.
 * Used only on the media loader's queue.
 */
final class MediaDownload {
    let url: URL
    private let handle: FileHandle
    private(set) var contentType = "public.mpeg-4-audio"
    private(set) var length: Int64?
    private(set) var written: Int64 = 0
    private(set) var complete = false
    private var waiting: [AVAssetResourceLoadingRequest] = []

    init(directory: URL) throws {
        url = directory.appendingPathComponent(UUID().uuidString + ".media")
        FileManager.default.createFile(atPath: url.path, contents: nil)
        handle = try FileHandle(forWritingTo: url)
    }

    var isWanted: Bool { waiting.contains { !$0.isCancelled && !$0.isFinished } }

    /** False when a request starts past the bytes here, such as an index at the end of a file. */
    func accepts(_ request: AVAssetResourceLoadingRequest) -> Bool {
        complete || length == nil || (request.dataRequest?.currentOffset ?? 0) <= written
    }

    func add(_ request: AVAssetResourceLoadingRequest) {
        if !serve(request) { waiting.append(request) }
    }

    func cancel(_ request: AVAssetResourceLoadingRequest) { waiting.removeAll { $0 === request } }

    func begin(contentType: String, length: Int64?) {
        self.contentType = contentType
        self.length = length
        serveWaiting()
    }

    func append(_ data: Data) throws {
        try handle.write(contentsOf: data)
        written += Int64(data.count)
        if length != nil { serveWaiting() }
    }

    func finish() {
        try? handle.close()
        complete = true
        length = written
        serveWaiting()
    }

    /** Deletes the file and returns the requests it still owed bytes. */
    func discard() -> [AVAssetResourceLoadingRequest] {
        try? handle.close()
        try? FileManager.default.removeItem(at: url)
        defer { waiting.removeAll() }
        return waiting.filter { !$0.isCancelled && !$0.isFinished }
    }

    private func serveWaiting() { waiting.removeAll { serve($0) } }

    /** Sends the bytes available so far. Returns true when the request needs nothing more. */
    private func serve(_ request: AVAssetResourceLoadingRequest) -> Bool {
        guard !request.isCancelled, !request.isFinished else { return true }
        guard let length else { return false }
        if let info = request.contentInformationRequest {
            info.contentType = contentType
            info.contentLength = length
            info.isByteRangeAccessSupported = true
        }
        if let data = request.dataRequest {
            let end = data.requestsAllDataToEndOfResource
                ? length : min(length, data.requestedOffset + Int64(data.requestedLength))
            do {
                try send(to: data, until: min(end, written))
            } catch {
                request.finishLoading(with: error)
                return true
            }
            guard data.currentOffset >= end || complete else { return false }
        }
        request.finishLoading()
        return true
    }

    private func send(to data: AVAssetResourceLoadingDataRequest, until end: Int64) throws {
        guard data.currentOffset < end else { return }
        let reader = try FileHandle(forReadingFrom: url)
        defer { try? reader.close() }
        try reader.seek(toOffset: UInt64(data.currentOffset))
        while data.currentOffset < end {
            let size = Int(min(1 << 20, end - data.currentOffset))
            guard let chunk = try reader.read(upToCount: size), !chunk.isEmpty else { throw URLError(.cannotOpenFile) }
            data.respond(with: chunk)
        }
    }
}
