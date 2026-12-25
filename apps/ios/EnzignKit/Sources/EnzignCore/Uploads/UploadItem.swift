import Foundation
import Observation

/** Where a file is in its upload. */
public enum UploadState: Equatable, Sendable {
    case waiting
    case sending(Int64)
    /** In the library folder, where it may have been before. */
    case done(existing: Bool)
    /** The folder doesn't take this type of file, or the file is empty or too large. */
    case refused
    /** With the server's explanation, when it gave one. */
    case failed(String?)

    public var finished: Bool {
        switch self {
        case .waiting, .sending: false
        case .done, .refused, .failed: true
        }
    }
}

@MainActor
@Observable
public final class UploadItem: Identifiable {
    public let source: any UploadSource
    public let request: UploadRequest
    public internal(set) var state: UploadState

    init(source: any UploadSource, request: UploadRequest, state: UploadState = .waiting) {
        self.source = source
        self.request = request
        self.state = state
    }
}

/** How far the queue is. */
public struct UploadCounts: Equatable, Sendable {
    public var total = 0
    public var added = 0
    public var existing = 0
    public var failed = 0

    public var finished: Int { added + existing + failed }
    public var busy: Bool { finished < total }

    public init(total: Int = 0, added: Int = 0, existing: Int = 0, failed: Int = 0) {
        self.total = total
        self.added = added
        self.existing = existing
        self.failed = failed
    }

    @MainActor
    init(_ items: [UploadItem]) {
        total = items.count
        for item in items {
            switch item.state {
            case .waiting, .sending: break
            case .done(existing: false): added += 1
            case .done(existing: true): existing += 1
            case .refused, .failed: failed += 1
            }
        }
    }

    /** "Adding 12 of 340" while files are left, then what became of them. */
    public func summary(onDevice: Bool) -> String {
        if busy { return "\(onDevice ? "Adding" : "Uploading") \(finished + 1) of \(total)" }
        let done = onDevice ? "added" : "uploaded"
        return [(added, done), (existing, "already in your library"), (failed, "not \(done)")]
            .filter { $0.0 > 0 }.map { "\($0.0) \($0.1)" }.joined(separator: " · ")
    }
}
