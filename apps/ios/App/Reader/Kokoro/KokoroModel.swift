import EnzignCore
import Foundation
import KokoroRuntime
import NaturalLanguage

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

    func render(_ input: KokoroInput, style: Data, speed: Float) throws -> KokoroAudio {
        var ids = input.ids
        let row = min(509, max(0, ids.count - 2))
        let offset = row * 256 * MemoryLayout<UInt32>.size
        guard style.count == 510 * 256 * MemoryLayout<UInt32>.size else { throw KokoroError.invalidOutput }
        var voice = style.withUnsafeBytes { bytes in
            (0..<256).map { index in
                let value = bytes.loadUnaligned(fromByteOffset: offset + index * 4, as: UInt32.self)
                return Float(bitPattern: UInt32(littleEndian: value))
            }
        }
        var result = KokoroResult()
        let ok = ids.withUnsafeMutableBufferPointer { idsBuffer in
            voice.withUnsafeMutableBufferPointer { voiceBuffer in
                kokoro_synthesize(pointer, idsBuffer.baseAddress, idsBuffer.count, voiceBuffer.baseAddress, speed, &result)
            }
        }
        guard ok != 0 else { throw KokoroError.invalidOutput }
        defer { kokoro_release_result(pointer, &result) }
        return try alignKokoro(
            input,
            samples: Array(UnsafeBufferPointer(start: result.samples, count: result.sample_count)),
            frames: Array(UnsafeBufferPointer(start: result.frames, count: result.frame_count))
        )
    }
}

actor KokoroModel {
    private var session: KokoroSessionHandle?
    private var americanLexicon: [String: String]?
    private var britishLexicon: [String: String]?
    private var vocab: [Character: Int64]?

    func chunks(_ text: String, fromWord: Int, british: Bool) throws -> KokoroChunks {
        if americanLexicon == nil { americanLexicon = try table("lexicon.tsv") }
        if british && britishLexicon == nil { britishLexicon = try table("lexicon-uk.tsv") }
        if vocab == nil {
            vocab = try Dictionary(uniqueKeysWithValues: table("vocab.tsv").map { key, value in
                guard key.count == 1, let token = Int64(value) else { throw KokoroError.invalidOutput }
                return (Character(key), token)
            })
        }
        guard let americanLexicon, let vocab else { throw KokoroError.invalidOutput }
        let regionalLexicon = british ? britishLexicon ?? [:] : [:]
        let pronunciation = EnglishPronunciation(lexicon: americanLexicon, regionalLexicon: regionalLexicon)
        return KokoroChunks(text, fromWord: fromWord, pronunciation: pronunciation, vocab: vocab)
    }

    func render(_ input: KokoroInput, style: Data, speed: Float) throws -> KokoroAudio {
        try Task.checkCancellation()
        guard ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue else {
            throw KokoroError.unsupportedText
        }
        if session == nil { session = try KokoroSessionHandle() }
        guard let session else { throw KokoroError.invalidOutput }
        return try session.render(input, style: style, speed: speed)
    }

    func release() {
        session = nil
        americanLexicon = nil
        britishLexicon = nil
        vocab = nil
    }

    private func table(_ name: String) throws -> [String: String] {
        let text = try String(contentsOf: KokoroResources.file(name), encoding: .utf8)
        return Dictionary(uniqueKeysWithValues: text.split(whereSeparator: \.isNewline).compactMap {
            let pair = $0.split(separator: "\t", maxSplits: 1, omittingEmptySubsequences: false)
            return pair.count == 2 ? (String(pair[0]), String(pair[1])) : nil
        })
    }
}

struct KokoroLanguage: Error {
    let code: String
}

struct KokoroChunk: Sendable {
    let audio: KokoroAudio
    let lastInBlock: Bool
}

actor KokoroPassage {
    private var block: ReaderPosition?
    private var chunks: KokoroChunks?
    private let model: KokoroModel
    private let id: String
    private var voice: Data?
    private let speed: Float

    init(model: KokoroModel, id: String, speed: Float) {
        self.model = model
        self.id = id
        self.speed = speed
    }

    func next(at position: ReaderPosition, text: String) async throws -> KokoroChunk {
        try Task.checkCancellation()
        if block != position {
            let ranges = readerWords(text)
            guard ranges.indices.contains(position.offset) else { throw KokoroError.unsupportedText }
            let excerpt = (text as NSString).substring(from: ranges[position.offset].location)
            if let language = nonEnglishLanguage(excerpt) { throw KokoroLanguage(code: language) }
            chunks = try await model.chunks(text, fromWord: position.offset, british: id.hasPrefix("b"))
            block = position
        }
        if voice == nil {
            voice = try Data(contentsOf: KokoroResources.file("voices/\(id).bin"), options: .mappedIfSafe)
        }
        guard let input = try chunks?.next(), let voice else { throw KokoroError.invalidOutput }
        let last = chunks?.hasMore == false
        let audio = try await model.render(input, style: voice, speed: speed)
        return KokoroChunk(audio: audio, lastInBlock: last)
    }

    private func nonEnglishLanguage(_ text: String) -> String? {
        let excerpt = String(text.prefix(600))
        guard readerWords(excerpt).count >= 5 else { return nil }
        let detector = NLLanguageRecognizer()
        detector.processString(excerpt)
        guard let best = detector.languageHypotheses(withMaximum: 1).first,
              best.key != .english, best.value >= 0.7 else { return nil }
        return best.key.rawValue
    }
}
