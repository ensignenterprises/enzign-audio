import Foundation

/**
 * Whether lossless music may arrive away from home as a smaller copy that
 * sounds the same to nearly everyone. Each device has its own choice.
 */
public struct AwayQuality: Sendable {
    /** The setting for hearing the original everywhere. */
    public static let originalKey = "original-away"

    private let original: @Sendable () -> Bool

    public init(original: @escaping @Sendable () -> Bool) { self.original = original }

    public var savesData: Bool { !original() }

    /**
     * Asks for the smaller copy of a track, or to prepare one. The server sends
     * the original while it has no copy, and one that doesn't know this always does.
     */
    static func savingData(_ path: String) -> String {
        guard ["/api/v1/media/tracks/", "/api/v1/library/prewarm/", "/library/prewarm/"].contains(where: path.hasPrefix) else { return path }
        return path + (path.contains("?") ? "&" : "?") + "quality=high"
    }
}
