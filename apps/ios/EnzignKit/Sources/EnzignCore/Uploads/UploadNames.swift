import Foundation

/** Names for new files that every server accepts, by the same rules as the Android and desktop apps. */
public enum UploadNames {
    /** Where new files go inside the chosen library folder on a server. */
    public static let serverFolder = "Uploads"
    /** Where they go on the device. Songs without an album tag show it as their album. */
    public static let deviceFolder = "My music"

    private static let unsafe = CharacterSet(charactersIn: "/\\:*?\"<>|").union(.controlCharacters)
    private static let reserved: Set<String> = Set(
        ["con", "prn", "aux", "nul"] + (1 ... 9).flatMap { ["com\($0)", "lpt\($0)"] }
    )

    /**
     * [name] without slashes, control or reserved characters, leading or
     * trailing dots or spaces, or Windows device names, in at most [limit]
     * UTF-8 bytes. Nil when nothing usable is left.
     */
    public static func safe(_ name: String, limit: Int = 200) -> String? {
        let replaced = String(String.UnicodeScalarView(name.unicodeScalars.map { unsafe.contains($0) ? "_" : $0 }))
        var cleaned = replaced.trimmingCharacters(in: CharacterSet(charactersIn: ".").union(.whitespacesAndNewlines))
        guard !cleaned.isEmpty else { return nil }
        let base = cleaned.split(separator: ".", maxSplits: 1).first.map { $0.lowercased() } ?? ""
        if reserved.contains(base) { cleaned = "_" + cleaned }
        guard cleaned.utf8.count > limit else { return cleaned }
        let ending = fileExtension(cleaned)
        var stem = String(cleaned.dropLast(ending.count))
        while !stem.isEmpty, stem.utf8.count + ending.utf8.count > limit { stem.removeLast() }
        while let last = stem.last, last == "." || last.isWhitespace { stem.removeLast() }
        return stem + ending
    }

    /** A file name's lowercase extension, such as ".mp3", or "". */
    public static func fileExtension(_ name: String) -> String {
        guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return "" }
        return name[dot...].lowercased()
    }

    /**
     * The folder for a batch. Music goes to [base], where tags group albums.
     * Spoken audio picked together is one book, so it gets its own folder
     * named after the first file.
     */
    public static func folder(kind: LibraryKind, names: [String], base: String) -> String {
        guard kind == .spoken, let first = names.first else { return base }
        let title = String(first.dropLast(fileExtension(first).count))
        return safe(title, limit: 100).map { "\(base)/\($0)" } ?? base
    }
}
