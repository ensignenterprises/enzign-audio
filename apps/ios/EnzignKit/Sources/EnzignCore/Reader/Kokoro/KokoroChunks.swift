import Foundation

public let kokoroSampleRate = 24_000
private let frameSamples = 600
private let maxSamples = 45 * kokoroSampleRate

public struct KokoroInput: Sendable {
    public let ids: [Int64]
    public let offsets: [Int]

    public init(ids: [Int64], offsets: [Int]) {
        self.ids = ids
        self.offsets = offsets
    }
}

public struct KokoroBoundary: Equatable, Sendable {
    public let sample: Int
    public let offset: Int
}

public struct KokoroAudio: Sendable {
    public let samples: [Float]
    public let words: [KokoroBoundary]
}

public struct KokoroChunks: Sendable {
    private let text: String
    private let ranges: [NSRange]
    private let pronunciation: EnglishPronunciation
    private let vocab: [Character: Int64]
    private let firstWord: Int
    private var index: Int

    public var hasMore: Bool { index < ranges.count }

    public init(_ text: String, fromWord: Int = 0, pronunciation: EnglishPronunciation, vocab: [Character: Int64]) {
        self.text = text
        self.ranges = readerWords(text)
        self.pronunciation = pronunciation
        self.vocab = vocab
        self.firstWord = max(0, fromWord)
        self.index = firstWord
    }

    public mutating func next() throws -> KokoroInput? {
        guard index < ranges.count else { return nil }
        let opening = index == firstWord
        let source = text as NSString
        var ids: [Int64] = [0]
        var offsets = [-1]
        func add(_ phones: String, offset: Int) throws {
            for phone in phones {
                guard let id = vocab[phone] else { throw KokoroError.invalidOutput }
                ids.append(id)
                offsets.append(phone == " " ? -1 : offset)
            }
        }
        while index < ranges.count {
            let word = try pronunciation.word(at: index, in: source, ranges: ranges)
            let count = word.phones.count + word.after.count
            guard count <= 498 else { throw KokoroError.unsupportedText }
            if ids.count > 1 && ids.count + count + 1 > 140 { break }
            if ids.count > 1 { try add(" ", offset: -1) }
            try add(word.phones, offset: word.offset)
            try add(word.after, offset: -1)
            index += 1
            let naturalBreak = word.sentenceEnd || (opening && word.after.contains { ",;:—".contains($0) })
            if naturalBreak && ids.count >= 18 { break }
        }
        return KokoroInput(ids: ids + [0], offsets: offsets + [-1])
    }
}

public func alignKokoro(_ input: KokoroInput, samples: [Float], frames: [Int64]) throws -> KokoroAudio {
    guard !samples.isEmpty, samples.count <= maxSamples, samples.allSatisfy(\.isFinite),
          frames.count == input.ids.count, frames.count == input.offsets.count,
          frames.allSatisfy({ $0 >= 0 && $0 <= maxSamples / frameSamples }),
          frames.reduce(0, +) * Int64(frameSamples) == samples.count else {
        throw KokoroError.invalidOutput
    }
    var words: [KokoroBoundary] = []
    var cursor = 0
    for (frame, offset) in zip(frames, input.offsets) {
        if offset >= 0 && frame > 0 && words.last?.offset != offset && cursor < samples.count {
            words.append(KokoroBoundary(sample: cursor, offset: offset))
        }
        cursor += Int(frame) * frameSamples
    }
    return KokoroAudio(samples: samples, words: words)
}
