import Foundation

/** What the server said about a file. Bytes from two versions must never be mixed. */
public struct TrackVersion: Codable, Equatable, Sendable {
    public let tag: String
    public let length: Int64
    public let type: String

    public init(tag: String, length: Int64, type: String) {
        self.tag = tag
        self.length = length
        self.type = type
    }

    /** Whether this is a smaller copy of a lossless file, which only plays away from home. */
    var smaller: Bool { tag.hasPrefix("\"high-") }

    /** How long piece [number] is when it is whole. */
    func pieceLength(_ number: Int64) -> Int64 {
        min(TrackPieces.pieceSize, length - number * TrackPieces.pieceSize)
    }
}

/**
 * The saved pieces of one track. Each piece is a file of [pieceSize] bytes, or
 * less at the end, whose name holds its number and version.
 */
public struct TrackPieces: Sendable {
    /** About half a minute of a phone-sized song, or five seconds of a lossless one. */
    public static let pieceSize: Int64 = 512 * 1024
    private static let description = "version"
    private static let checkAgain: TimeInterval = 10 * 60

    let folder: URL
    let audio: SavedAudio

    private var descriptionFile: URL { folder.appendingPathComponent(Self.description) }

    public var version: TrackVersion? {
        guard let data = try? Data(contentsOf: descriptionFile),
              let version = try? JSONDecoder().decode(TrackVersion.self, from: data), version.length > 0
        else { return nil }
        return version
    }

    /** The server confirmed this version so recently that asking again would only delay playback. */
    public var recentlyChecked: Bool {
        let age = audio.now().timeIntervalSince(Self.lastPlayed(folder))
        // File systems round times, so a check just now can look a moment ahead.
        guard age > -1, age < Self.checkAgain else { return false }
        // At home, the server has the original for a track that was saved smaller.
        return audio.savesData() || version?.smaller != true
    }

    public func checked() {
        try? FileManager.default.setAttributes([.modificationDate: audio.now()], ofItemAtPath: descriptionFile.path)
    }

    /** Starts saving [version], dropping pieces of any other. */
    public func begin(_ version: TrackVersion) {
        if self.version == version { return checked() }
        // Without a tag, nobody could tell later whether the pieces are still right.
        guard !version.tag.isEmpty, audio.fits(version.length) else { return }
        audio.change {
            let before = SavedAudio.size(of: folder)
            try? FileManager.default.removeItem(at: folder)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try JSONEncoder().encode(version).write(to: descriptionFile, options: .atomic)
            checked()
            return SavedAudio.size(of: folder) - before
        }
    }

    public func forget() {
        audio.change(adds: false) {
            let before = SavedAudio.size(of: folder)
            try? FileManager.default.removeItem(at: folder)
            return SavedAudio.size(of: folder) - before
        }
    }

    /** The saved bytes from [position] to the end of its piece, or nil if they are not here. */
    public func read(_ version: TrackVersion, from position: Int64) -> Data? {
        let number = position / Self.pieceSize
        guard position < version.length,
              let data = try? Data(contentsOf: piece(version, number)), data.count == version.pieceLength(number)
        else { return nil }
        return data.dropFirst(Int(position % Self.pieceSize))
    }

    /** Where the bytes missing from [position] end: at the next saved piece, or at the end of the file. */
    public func missingUntil(_ version: TrackVersion, from position: Int64) -> Int64 {
        var number = position / Self.pieceSize + 1
        while number * Self.pieceSize < version.length, !has(version, number) { number += 1 }
        return min(number * Self.pieceSize, version.length)
    }

    /** Whether at least half is here, so that a player can fetch what is missing on the way. */
    public func isMostlySaved(_ version: TrackVersion) -> Bool {
        let pieces = (version.length + Self.pieceSize - 1) / Self.pieceSize
        return (0..<pieces).filter { has(version, $0) }.count * 2 >= pieces
    }

    func has(_ version: TrackVersion, _ number: Int64) -> Bool {
        let attributes = try? FileManager.default.attributesOfItem(atPath: piece(version, number).path)
        return (attributes?[.size] as? NSNumber)?.int64Value == version.pieceLength(number)
    }

    func save(_ version: TrackVersion, _ number: Int64, _ data: Data) {
        audio.change {
            // Another version may have taken over, or the system deleted the description.
            guard self.version == version, !has(version, number) else { return 0 }
            try data.write(to: piece(version, number), options: .atomic)
            return Int64(data.count)
        }
    }

    private func piece(_ version: TrackVersion, _ number: Int64) -> URL {
        folder.appendingPathComponent("\(number)-\(stableName(version.tag))")
    }

    static func lastPlayed(_ folder: URL) -> Date {
        let file = folder.appendingPathComponent(description)
        return (try? FileManager.default.attributesOfItem(atPath: file.path)[.modificationDate] as? Date) ?? .distantPast
    }
}

/** A file name for any text that is the same in every run: 128 bits of FNV-1a. */
func stableName(_ text: String) -> String {
    func hash(_ start: UInt64) -> UInt64 {
        text.utf8.reduce(start) { ($0 ^ UInt64($1)) &* 0x100_0000_01b3 }
    }
    return [hash(0xcbf2_9ce4_8422_2325), hash(0x9e37_79b9_7f4a_7c15)]
        .map { String(repeating: "0", count: $0.leadingZeroBitCount / 4) + ($0 == 0 ? "" : String($0, radix: 16)) }.joined()
}
