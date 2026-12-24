import EnzignCore
import Foundation
import UniformTypeIdentifiers

/** What AVPlayer needs to know from a media response's headers. */
extension MediaLoader {
    static func totalLength(_ response: HTTPURLResponse) -> Int64? {
        if let range = response.value(forHTTPHeaderField: "Content-Range"),
           let slash = range.lastIndex(of: "/"), let total = Int64(range[range.index(after: slash)...]) {
            return total
        }
        if response.statusCode == 200, response.expectedContentLength > 0 { return response.expectedContentLength }
        return nil
    }

    /** The version a response came from, or nil for a conversion, which has none until it is done. */
    static func version(_ response: HTTPURLResponse) -> TrackVersion? {
        guard let total = totalLength(response), let tag = response.value(forHTTPHeaderField: "ETag"),
              response.value(forHTTPHeaderField: "Accept-Ranges")?.lowercased() == "bytes" else { return nil }
        return TrackVersion(tag: tag, length: total, type: response.mimeType ?? "")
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
