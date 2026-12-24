import Foundation

/** A license text the app carries, and where its file is in the app's bundle. */
public enum LicenseDocument: String, CaseIterable, Hashable, Sendable {
    case notice = "Notices and credits"
    case apache = "Apache License 2.0"
    case go = "Go libraries"
    case kokoro = "Kokoro voices"
    case americanWords = "American English pronunciations"
    case britishWords = "British English pronunciations"
    case onnx = "ONNX Runtime"
    case onnxParts = "ONNX Runtime’s libraries"

    public var title: String { rawValue }

    public var file: String {
        switch self {
        case .notice: "NOTICE"
        case .apache: "LICENSE"
        case .go: "go-modules.txt"
        case .kokoro: "kokoro/licenses/Kokoro-credits.txt"
        case .americanWords: "kokoro/licenses/CMUdict.txt"
        case .britishWords: "kokoro/licenses/MFA-English-UK.txt"
        case .onnx: "kokoro/licenses/ONNXRuntime.txt"
        case .onnxParts: "kokoro/licenses/ONNXRuntime-ThirdPartyNotices.txt"
        }
    }

    /**
     * A license text as paragraphs. The files break their lines at about 75
     * characters, wider than a phone, so a long line that runs on is joined
     * to the next one. Lists, headings and rules keep their own lines.
     */
    public static func paragraphs(_ text: String) -> [String] {
        var paragraphs: [String] = []
        var previous = ""
        for line in text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
            let line = line.trimmingCharacters(in: .whitespaces)
            defer { previous = line }
            if line.isEmpty { continue }
            if previous.isEmpty {
                paragraphs.append(line)
            } else {
                let runsOn = previous.count >= 50 && (line.first?.isLetter == true || line.first?.isNumber == true)
                paragraphs[paragraphs.count - 1] += (runsOn ? " " : "\n") + line
            }
        }
        return paragraphs
    }
}
