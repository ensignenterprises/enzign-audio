import Foundation

public struct CustomVoices: Sendable {
    public struct Voice: Equatable, Sendable {
        public let id: String
        public let name: String
    }

    public enum Problem: Error { case invalidVoice, invalidName, duplicateName }

    public static let bytes = 510 * 256 * MemoryLayout<Float>.size
    public static let prefix = "custom-"
    private static let recordingPrefix = "voice-recording-"
    private let root: URL

    public init(root: URL) {
        self.root = root
    }

    /** A raw recording, kept only until it is decoded. */
    public static func newRecording(in folder: URL = FileManager.default.temporaryDirectory) -> URL {
        folder.appendingPathComponent("\(recordingPrefix)\(UUID().uuidString).caf")
    }

    /**
     Deletes recordings and unfinished voices left behind when the app died. Nothing shows them, so nobody
     could delete them. Call it at launch, before anything records or saves.
     */
    public func discardLeftovers(recordings: URL = FileManager.default.temporaryDirectory) {
        let fm = FileManager.default
        func discard(in folder: URL, where matches: (String) -> Bool) {
            for name in ((try? fm.contentsOfDirectory(atPath: folder.path)) ?? []) where matches(name) {
                try? fm.removeItem(at: folder.appendingPathComponent(name))
            }
        }
        discard(in: recordings) { $0.hasPrefix(Self.recordingPrefix) }
        discard(in: root) { $0.hasPrefix(".") && UUID(uuidString: String($0.dropFirst())) != nil }
    }

    private func directory(_ id: String) throws -> URL {
        guard id.hasPrefix(Self.prefix),
              let uuid = UUID(uuidString: String(id.dropFirst(Self.prefix.count))),
              Self.prefix + uuid.uuidString == id else { throw Problem.invalidVoice }
        let url = root.appendingPathComponent(id, isDirectory: true)
        let info = try url.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard info.isDirectory == true, info.isSymbolicLink != true else { throw Problem.invalidVoice }
        return url
    }

    public func list() throws -> [Voice] {
        let fm = FileManager.default
        if !fm.fileExists(atPath: root.path) { return [] }
        let names = try fm.contentsOfDirectory(atPath: root.path)
        return names.compactMap { id -> Voice? in
            guard let url = try? directory(id),
                  let file = try? checkedPack(url),
                  fm.isReadableFile(atPath: file.path),
                  let name = try? String(contentsOf: url.appendingPathComponent("name"), encoding: .utf8),
                  (1...40).contains(name.count) else { return nil }
            return Voice(id: id, name: name)
        }.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private func checkedPack(_ directory: URL) throws -> URL {
        let url = directory.appendingPathComponent("voice.bin")
        let info = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard info.isRegularFile == true, info.isSymbolicLink != true,
              info.fileSize == Self.bytes else { throw Problem.invalidVoice }
        return url
    }

    public static func validate(_ data: Data) throws {
        guard data.count == bytes else { throw Problem.invalidVoice }
        try data.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            for offset in stride(from: 0, to: data.count, by: 4) {
                let bits = raw.loadUnaligned(fromByteOffset: offset, as: UInt32.self)
                guard Float(bitPattern: UInt32(littleEndian: bits)).isFinite else { throw Problem.invalidVoice }
            }
        }
    }

    public func pack(_ id: String) throws -> Data {
        let data = try Data(contentsOf: checkedPack(directory(id)))
        try Self.validate(data)
        return data
    }

    public func save(name raw: String, pack: Data) throws -> Voice {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...40).contains(name.count), name.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw Problem.invalidName
        }
        try Self.validate(pack)
        let fm = FileManager.default
        var folder = root
        try fm.createDirectory(at: folder, withIntermediateDirectories: true)
        #if os(iOS)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try folder.setResourceValues(values)
        #endif
        guard try !list().contains(where: { $0.name.localizedCaseInsensitiveCompare(name) == .orderedSame })
        else { throw Problem.duplicateName }
        let uuid = UUID().uuidString
        let id = Self.prefix + uuid
        let draft = folder.appendingPathComponent(".\(uuid)", isDirectory: true)
        try fm.createDirectory(at: draft, withIntermediateDirectories: false)
        do {
            try Data(name.utf8).write(to: draft.appendingPathComponent("name"))
            try pack.write(to: draft.appendingPathComponent("voice.bin"))
            try fm.moveItem(at: draft, to: folder.appendingPathComponent(id, isDirectory: true))
        } catch {
            try? fm.removeItem(at: draft)
            throw error
        }
        return Voice(id: id, name: name)
    }

    public func remove(_ id: String) throws {
        try FileManager.default.removeItem(at: directory(id))
    }
}

extension ReaderWordIndex {
    public static func preview(_ sentence: String) -> ReaderWordIndex {
        ReaderWordIndex(chapters: [ReaderChapter(title: "", blocks: [sentence])])
    }
}
