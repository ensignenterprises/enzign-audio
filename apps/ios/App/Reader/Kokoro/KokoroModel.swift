import EnzignCore
import Foundation
import KokoroRuntime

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
        let model = try KokoroResources.file("model.onnx")
        guard let opened = model.path.withCString({ kokoro_open($0) }) else { throw KokoroError.invalidOutput }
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
    private var slowChunks = 0

    func chunks(_ text: String, british: Bool) throws -> KokoroChunks {
        if session == nil { session = try KokoroSessionHandle() }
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
        return KokoroChunks(text, pronunciation: pronunciation, vocab: vocab)
    }

    func render(_ input: KokoroInput, style: Data, speed: Float) throws -> KokoroAudio {
        try Task.checkCancellation()
        guard ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue else {
            throw KokoroError.unsupportedText
        }
        guard let session else { throw KokoroError.unsupportedText }
        let start = ContinuousClock.now
        let audio = try session.render(input, style: style, speed: speed)
        let elapsed = start.duration(to: .now).components
        let seconds = Double(elapsed.seconds) + Double(elapsed.attoseconds) / 1e18
        slowChunks = seconds >= Double(audio.samples.count) / Double(kokoroSampleRate) ? slowChunks + 1 : 0
        if slowChunks >= 2 { throw KokoroError.tooSlow }
        return audio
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

actor KokoroPassage {
    private var chunks: KokoroChunks
    private let model: KokoroModel
    private let voice: Data
    private let speed: Float

    init(model: KokoroModel, chunks: KokoroChunks, id: String, speed: Float) throws {
        self.model = model
        self.chunks = chunks
        self.speed = speed
        self.voice = try Data(contentsOf: KokoroResources.file("voices/\(id).bin"), options: .mappedIfSafe)
    }

    func next() async throws -> KokoroAudio? {
        try Task.checkCancellation()
        guard let input = try chunks.next() else { return nil }
        return try await model.render(input, style: voice, speed: speed)
    }
}
