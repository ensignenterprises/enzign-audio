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
        guard let cleaned = clean(name) else { return nil }
        guard cleaned.utf8.count > limit else { return cleaned }
        let ending = fileExtension(cleaned)
        return shorten(String(cleaned.dropLast(ending.count)), to: limit - ending.utf8.count) + ending
    }

    /** A folder's name by the same rules. All of it is the name, so a dot in it starts no extension. */
    private static func safeFolder(_ name: String, limit: Int = 100) -> String {
        guard let cleaned = clean(name) else { return "_" }
        return cleaned.utf8.count > limit ? shorten(cleaned, to: limit) : cleaned
    }

    private static func clean(_ name: String) -> String? {
        let replaced = String(String.UnicodeScalarView(name.unicodeScalars.map { unsafe.contains($0) ? "_" : $0 }))
        let cleaned = replaced.trimmingCharacters(in: CharacterSet(charactersIn: ".").union(.whitespacesAndNewlines))
        guard !cleaned.isEmpty else { return nil }
        let base = cleaned.split(separator: ".", maxSplits: 1).first.map { $0.lowercased() } ?? ""
        return reserved.contains(base) ? "_" + cleaned : cleaned
    }

    private static func shorten(_ name: String, to limit: Int) -> String {
        var stem = name
        while !stem.isEmpty, stem.utf8.count > limit { stem.removeLast() }
        while let last = stem.last, last == "." || last.isWhitespace { stem.removeLast() }
        return stem
    }

    /** A file name's lowercase extension, such as ".mp3", or "". */
    public static func fileExtension(_ name: String) -> String {
        guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return "" }
        return name[dot...].lowercased()
    }

    /**
     * Says where each file of [pick] goes inside the library folder. Files keep
     * the folders they came in, because those hold books and untagged albums
     * together. Spoken audio chosen together is one book, so it gets a folder
     * named after the first file. All of a spoken pick sits in one more folder,
     * because books often start with the same name, such as 01.mp3, and must not
     * merge. That name is the same each time the same files or folder are chosen,
     * so the library finds what it already has.
     */
    static func folders(kind: LibraryKind, pick: AudioPick, base: String) -> (any UploadSource) -> String {
        // Files that came in a folder of their own keep to it, whatever else was chosen with them.
        let together = pick.files.filter { $0.origin == nil }
        let title = together.map(\.name).min().map { String($0.dropLast(fileExtension($0).count)) }
        let first = (pick.folder == nil ? title : pick.files.lazy.compactMap(\.folders.first).first) ?? "_"
        let identity = pick.folder ?? together.map { "\($0.name)\n\($0.size)" }.sorted().joined(separator: "\n")
        return { file in
            guard kind == .spoken else { return path([base], file.folders) }
            let name = file.origin == nil ? first : file.folders.first ?? first
            let batch = "\(safeFolder(name, limit: 60)) \(shortHash(file.origin ?? identity))"
            return path([base, batch], file.folders.isEmpty ? [first] : file.folders)
        }
    }

    /** Joins safe names within the server's limits. The outermost of [folders] go first when there are too many. */
    private static func path(_ fixed: [String], _ folders: [String]) -> String {
        var kept = folders.map { safeFolder($0) }
        while fixed.count + kept.count > 8 || (fixed + kept).joined(separator: "/").utf8.count > 400 { kept.removeFirst() }
        return (fixed + kept).joined(separator: "/")
    }

    /** FNV-1a: the same in every run, unlike Swift's own hash. */
    private static func shortHash(_ text: String) -> String {
        let hash = text.utf8.reduce(UInt32(2_166_136_261)) { ($0 ^ UInt32($1)) &* 16_777_619 }
        let digits = String(hash, radix: 16)
        return String(repeating: "0", count: 8 - digits.count) + digits
    }
}
