import AVFoundation
import Foundation

/** One AVPlayer request, and the item it belongs to. Used only on the media loader's queue. */
final class MediaRequest {
    let loading: AVAssetResourceLoadingRequest
    let path: String
    let owner: AVAssetResourceLoader
    private let failures: MediaFailures

    init(_ loading: AVAssetResourceLoadingRequest, path: String, owner: AVAssetResourceLoader, failures: MediaFailures) {
        self.loading = loading
        self.path = path
        self.owner = owner
        self.failures = failures
    }

    var isActive: Bool { !loading.isCancelled && !loading.isFinished }
    /** Where the next byte goes. A resumed request continues after the bytes AVPlayer already has. */
    var offset: Int64 { loading.dataRequest?.currentOffset ?? 0 }
    /** The end of a bounded request; nil when it wants everything. */
    var end: Int64? {
        guard let data = loading.dataRequest, !data.requestsAllDataToEndOfResource else { return nil }
        return data.requestedOffset + Int64(data.requestedLength)
    }

    func describe(contentType: String, length: Int64, ranges: Bool) {
        guard let info = loading.contentInformationRequest, info.contentType == nil else { return }
        info.contentType = contentType
        info.contentLength = length
        info.isByteRangeAccessSupported = ranges
    }

    func respond(with data: Data) {
        guard !data.isEmpty else { return }
        let start = offset
        loading.dataRequest?.respond(with: data)
        failures.recovered(start..<(start + Int64(data.count)), for: owner)
    }

    func finish() { loading.finishLoading() }

    func fail(_ error: Error) {
        failures.record(error, at: offset, for: owner)
        loading.finishLoading(with: error)
    }
}

/**
 * Where each playing item's loads gave up, until those bytes arrive for that
 * item. Kept per item, so another load of the same track can't hide a gap.
 */
final class MediaFailures: @unchecked Sendable {
    private final class Gaps { var errors: [Int64: Error] = [:] }
    private let lock = NSLock()
    private let items = NSMapTable<AVAssetResourceLoader, Gaps>.weakToStrongObjects()

    func record(_ error: Error, at offset: Int64, for item: AVAssetResourceLoader) {
        lock.withLock {
            let gaps = items.object(forKey: item) ?? Gaps()
            gaps.errors[offset] = error
            items.setObject(gaps, forKey: item)
        }
    }

    func recovered(_ range: Range<Int64>, for item: AVAssetResourceLoader) {
        lock.withLock {
            guard let gaps = items.object(forKey: item) else { return }
            gaps.errors = gaps.errors.filter { !range.contains($0.key) }
        }
    }

    func error(for item: AVAssetResourceLoader) -> Error? {
        lock.withLock { items.object(forKey: item)?.errors.values.first }
    }
}
