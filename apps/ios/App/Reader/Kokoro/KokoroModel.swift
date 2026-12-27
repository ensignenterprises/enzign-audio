import EnzignCore
import Foundation
import KokoroRuntime
import NaturalLanguage
import UIKit

struct ReaderVoice {
    let identifier: String
    let label: String
}

enum KokoroResources {
    static let root = Bundle.main.resourceURL?.appendingPathComponent("kokoro", isDirectory: true)

    static func file(_ name: String) throws -> URL {
        guard let root else { throw KokoroError.invalidOutput }
        return root.appendingPathComponent(name)
    }

    static func voices() -> [ReaderVoice] {
        guard let url = try? file("voices.txt"), let list = try? String(contentsOf: url, encoding: .utf8) else {
            return []
        }
        return list.split(whereSeparator: \.isNewline).map { id in
            let name = id.split(separator: "_").last?.capitalized ?? String(id)
            let region = id.hasPrefix("b") ? "UK" : "US"
            return ReaderVoice(identifier: "kokoro:\(id)", label: "Kokoro · \(name) (\(region))")
        }
    }

    static var custom: CustomVoices {
        CustomVoices(root: URL.applicationSupportDirectory.appendingPathComponent("ReaderVoices", isDirectory: true))
    }

    /** False in a build without the voice encoder. */
    static var canAddVoices: Bool {
        (try? file("voice.onnx")).map { FileManager.default.fileExists(atPath: $0.path) } ?? false
    }

    static func customVoices() -> [ReaderVoice] {
        ((try? custom.list()) ?? []).map { ReaderVoice(identifier: "kokoro:\($0.id)", label: $0.name) }
    }

    static func style(_ id: String) throws -> Data {
        if id.hasPrefix(CustomVoices.prefix) { return try custom.pack(id) }
        guard id.allSatisfy({ $0.isASCII && ($0.isLetter || $0 == "_") }) else { throw KokoroError.invalidOutput }
        return try Data(contentsOf: file("voices/\(id).bin"), options: .mappedIfSafe)
    }
}

private final class KokoroSessionHandle {
    let pointer: OpaquePointer

    init() throws {
        guard let model = try? KokoroResources.file("model.onnx") else { throw KokoroError.invalidModel }
        var invalid: Int32 = 0
        guard let opened = model.path.withCString({ kokoro_open($0, &invalid) }) else {
            throw invalid == 0 ? KokoroError.invalidOutput : KokoroError.invalidModel
        }
        pointer = opened
    }

    deinit { kokoro_close(pointer) }

    func render(_ tokens: [Int64], style: Data, speed: Float) throws -> RawSpeech {
        var ids = tokens
        // The voice's style for this many sounds, without the two blank tokens around them.
        let row = min(509, max(0, ids.count - 3))
        let offset = row * 256 * MemoryLayout<UInt32>.size
        guard style.count == 510 * 256 * MemoryLayout<UInt32>.size else { throw KokoroError.invalidOutput }
        var voice = style.withUnsafeBytes { bytes in
            (0..<256).map { index in
                let value = bytes.loadUnaligned(fromByteOffset: offset + index * 4, as: UInt32.self)
                return Float(bitPattern: UInt32(littleEndian: value))
            }
        }
        var result = KokoroResult()
        let began = ProcessInfo.processInfo.systemUptime
        let ok = ids.withUnsafeMutableBufferPointer { idsBuffer in
            voice.withUnsafeMutableBufferPointer { voiceBuffer in
                kokoro_synthesize(pointer, idsBuffer.baseAddress, idsBuffer.count, voiceBuffer.baseAddress, speed, &result)
            }
        }
        guard ok != 0 else { throw KokoroError.invalidOutput }
        defer { kokoro_release_result(pointer, &result) }
        return try RawSpeech(
            samples: Array(UnsafeBufferPointer(start: result.samples, count: result.sample_count)),
            frames: Array(UnsafeBufferPointer(start: result.frames, count: result.frame_count)),
            took: ProcessInfo.processInfo.systemUptime - began
        )
    }
}

/** Ends a synthesis that nobody will hear. Works from any thread while the model is busy. */
final class KokoroInterrupter: @unchecked Sendable {
    private let lock = NSLock()
    private var session: OpaquePointer?

    func attach(_ session: OpaquePointer?) {
        lock.withLock { self.session = session }
    }

    func interrupt() {
        lock.withLock {
            if let session { kokoro_interrupt(session) }
        }
    }
}

actor KokoroModel {
    nonisolated let interrupter = KokoroInterrupter()
    private var session: KokoroSessionHandle?
    private var tables: EnglishTables?
    private var americanLexicon: SoundTable?
    private var britishLexicon: SoundTable?
    private var vocab: [Character: Int64]?

    func pronunciation(british: Bool) throws -> EnglishPronunciation {
        let words = try tables ?? EnglishTables(String(contentsOf: KokoroResources.file("english.tsv"), encoding: .utf8))
        let common = try americanLexicon ?? lexicon("lexicon.tsv")
        if british && britishLexicon == nil { britishLexicon = try lexicon("lexicon-uk.tsv") }
        tables = words
        americanLexicon = common
        return EnglishPronunciation(EnglishSounds(tables: words, lexicon: common, regional: british ? britishLexicon : nil))
    }

    func vocabulary() throws -> [Character: Int64] {
        if let vocab { return vocab }
        let rows = try String(contentsOf: KokoroResources.file("vocab.tsv"), encoding: .utf8).split(whereSeparator: \.isNewline)
        let loaded = try Dictionary(uniqueKeysWithValues: rows.map { row in
            guard let symbol = row.first, let token = Int64(row.dropFirst(2)) else { throw KokoroError.invalidOutput }
            return (symbol, token)
        })
        vocab = loaded
        return loaded
    }

    func render(_ tokens: [Int64], style: Data, speed: Float) throws -> RawSpeech {
        try Task.checkCancellation()
        if session == nil { session = try KokoroSessionHandle() }
        guard let session else { throw KokoroError.invalidOutput }
        interrupter.attach(session.pointer)
        // Opening the model takes a moment, in which the reading can have stopped.
        try Task.checkCancellation()
        return try session.render(tokens, style: style, speed: speed)
    }

    func release() {
        interrupter.attach(nil)
        session = nil
        tables = nil
        americanLexicon = nil
        britishLexicon = nil
        vocab = nil
    }

    /** Mapped files take no memory of their own, and iOS can drop their pages at any time. */
    private func lexicon(_ name: String) throws -> SoundTable {
        try SoundTable(Data(contentsOf: KokoroResources.file(name), options: .mappedIfSafe))
    }
}

/** Prepares one reading, piece by piece. */
actor KokoroReading {
    private let model: KokoroModel
    private let id: String
    private let speed: Float
    private let index: ReaderWordIndex
    private let start: ReaderPosition
    private let languages: Set<String>
    private var script: NarrationScript?
    private var voice: Data?

    /** - Parameter languages: The languages that system voices on this device can read. */
    init(model: KokoroModel, id: String, speed: Float, index: ReaderWordIndex, start: ReaderPosition, languages: Set<String>) {
        self.model = model
        self.id = id
        self.speed = speed
        self.index = index
        self.start = start
        self.languages = languages
    }

    func next() async throws -> SpeechQueue.Item {
        if script == nil {
            let pronunciation = try await model.pronunciation(british: id.hasPrefix("b"))
            script = NarrationScript(index, from: start, pronunciation: pronunciation) { [languages] in
                foreignLanguage($0, readable: languages)
            }
        }
        switch script?.next() ?? .end {
        case .speak(let piece):
            let tokens = try await piece.tokens(model.vocabulary())
            let style = try voice ?? KokoroResources.style(id)
            voice = style
            let speech = try await model.render(tokens.ids, style: style, speed: speed * bookPace)
            return .speech(try piece.paced(speech, tokens: tokens, speed: speed))
        case .foreign(let at, let language): return .foreign(at, language: language)
        case .end: return .end
        }
    }
}

/** The language of a passage that a system voice should read, such as "fr". */
private func foreignLanguage(_ text: String, readable: Set<String>) -> String? {
    let excerpt = String(text.prefix(600))
    let latin = isMostlyLatin(excerpt)
    guard !latin || readerWords(excerpt).count >= 5 else { return nil }
    let detector = NLLanguageRecognizer()
    detector.processString(excerpt)
    let best = detector.languageHypotheses(withMaximum: 1).first
    let language = (best?.key.rawValue ?? "und").baseLanguage
    // The natural voice has no sounds for other scripts.
    if !latin { return readable.contains(language) || needsItsOwnVoice(text) ? language : nil }
    // Without a voice of its own, a French sentence sounds better in this voice than not at all.
    guard let best, best.key != .english, best.value >= 0.7, readable.contains(language) else { return nil }
    return language
}

extension String {
    /** The "zh" of "zh-Hans" and "zh-CN". */
    var baseLanguage: String { String(prefix { $0 != "-" }) }
}

/** Keeps the phone cool, and within the processor time iOS allows an app that plays with the screen off. */
@MainActor
final class KokoroWorkload {
    private var reserve = SpeechReserve()
    private var used = processorSeconds()
    private var began = ProcessInfo.processInfo.systemUptime
    private static let share = 0.6
    private static let enough = 15.0

    func hasRoom(_ seconds: Double) throws -> Bool {
        let heat = ProcessInfo.processInfo.thermalState
        if heat == .critical { throw KokoroError.tooHot }
        let room = reserve.hasRoom(seconds, warm: heat == .serious)
        let now = ProcessInfo.processInfo.systemUptime
        let busy = processorSeconds()
        if UIApplication.shared.applicationState != .background || seconds < Self.enough {
            (used, began) = (busy, now)
            return room
        }
        guard room, busy - used <= (now - began) * Self.share else { return false }
        (used, began) = (busy, now)
        return true
    }
}

private func processorSeconds() -> Double {
    Double(clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID)) / 1_000_000_000
}
