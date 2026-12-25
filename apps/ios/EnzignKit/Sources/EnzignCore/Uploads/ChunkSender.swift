import EnzignAPI
import Foundation
import OpenAPIRuntime

public typealias Upload = Components.Schemas.Upload
public typealias UploadRequest = Components.Schemas.UploadRequest
public typealias UploadPolicy = Components.Schemas.UploadPolicy
public typealias UploadFolder = Components.Schemas.UploadFolder

/** A picked file the app can read from any byte offset. */
public protocol UploadSource: Sendable {
    var name: String { get }
    var size: Int64 { get }
    /** The folders the file was in, from the chosen one down. Empty for a file chosen on its own. */
    var folders: [String] { get }
    /** Names the folder the file came in, for one whose other files may be added later. Nil when the pick decides. */
    var origin: String? { get }
    /** Up to [count] bytes at [offset]. Fewer mean the file ended. */
    func read(at offset: Int64, count: Int) async throws -> Data
    /** The library has the whole file. */
    func added()
}

extension UploadSource {
    public var folders: [String] { [] }
    public var origin: String? { nil }
    public func added() {}
}

public struct ShortFile: Error {}

/** Trying again doesn't help, unlike with a lost connection. */
struct UnreadableFile: Error {
    let underlying: Error
}

/**
 * Sends one file in chunks and completes it. A dropped connection is retried
 * from the offset the server reports, so a switch between home and the tunnel
 * loses at most one chunk.
 */
public struct ChunkSender: Sendable {
    // Six retries wait about a minute in all, longer than the server takes to
    // release an upload whose connection dropped mid-chunk.
    private static let retries = 6
    private static let largestChunk = 2 << 20
    private let client: Client
    private let pause: @Sendable (Double) async throws -> Void

    public init(client: Client, pause: @escaping @Sendable (Double) async throws -> Void = { try await Task.sleep(for: .seconds($0)) }) {
        self.client = client
        self.pause = pause
    }

    public func send(
        _ source: UploadSource, _ request: UploadRequest, chunkBytes: Int,
        progress: @Sendable (Int64) async -> Void
    ) async throws -> Upload {
        var upload = try await client.createUpload(body: .json(request)).created.body.json
        let chunk = min(max(chunkBytes, 1), Self.largestChunk)
        do {
            var failures = 0
            while !upload.completed {
                try Task.checkCancellation()
                await progress(upload.offset)
                do {
                    if upload.offset < upload.size {
                        let length = Int(min(Int64(chunk), upload.size - upload.offset))
                        let data = try await read(source, at: upload.offset, count: length)
                        upload = try await append(data, to: upload)
                    } else {
                        // Completing again after a lost response returns the same result.
                        upload = try await client.completeUpload(path: .init(uploadId: upload.id)).ok.body.json
                    }
                    failures = 0
                } catch where Self.canRetry(error) {
                    failures += 1
                    // After a 409 the server may even have let go of bytes, so it says where to go on from.
                    upload = try await recover(upload, failures: failures, after: error)
                }
            }
            return upload
        } catch {
            // Refused, failed or abandoned: free the server's slot rather than
            // wait for expiry, even when this task was cancelled.
            let id = upload.id
            let client = client
            await Task.detached { _ = try? await client.cancelUpload(path: .init(uploadId: id)) }.value
            throw error
        }
    }

    private func append(_ data: Data, to upload: Upload) async throws -> Upload {
        try await client.appendUpload(
            path: .init(uploadId: upload.id), headers: .init(uploadOffset: upload.offset), body: .binary(HTTPBody(data))
        ).ok.body.json
    }

    private func read(_ source: any UploadSource, at offset: Int64, count: Int) async throws -> Data {
        do {
            let data = try await source.read(at: offset, count: count)
            guard data.count == count else { throw ShortFile() }
            return data
        } catch {
            throw UnreadableFile(underlying: error)
        }
    }

    /** Waits, then reads the server's offset. If that fails too, the next append finds out. */
    private func recover(_ upload: Upload, failures: Int, after error: Error) async throws -> Upload {
        try await wait(failures, after: error)
        do {
            return try await client.getUpload(path: .init(uploadId: upload.id)).ok.body.json
        } catch where error.isConnectionFailure && !Task.isCancelled {
            return upload
        }
    }

    private func wait(_ failures: Int, after error: Error) async throws {
        guard failures <= Self.retries else { throw error }
        try await pause(Double(1 << (failures - 1)))
    }

    /** A 409 means the server holds a different offset, such as after a lost response. */
    private static func canRetry(_ error: Error) -> Bool {
        !Task.isCancelled && !(error is UnreadableFile) && (error.serverStatus == 409 || error.isConnectionFailure)
    }
}
