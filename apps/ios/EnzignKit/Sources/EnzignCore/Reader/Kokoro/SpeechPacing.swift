import Foundation

public let kokoroSampleRate = 24_000
private let frameSamples = 600
private let maxSamples = 90 * kokoroSampleRate
private let hop = kokoroSampleRate / 200
private let fade = kokoroSampleRate / 250

// Milliseconds.
private let strayPause = 150
private let cutClause = 200
private let edgeBefore = 30
/** The token lengths run about this far behind the sound. */
private let lag = 50
private let edgeAfter = 60

private extension Rest {
    /** What is left of a pause the model made, and the least it may be. */
    var pause: ClosedRange<Int> {
        switch self {
        case .none: 0...90
        case .clause: 0...260
        case .sentence: 350...450
        case .paragraph: 650...750
        case .heading: 1000...1100
        }
    }
}

/** The model's sound for a piece, with the length of each token in frames of 25 ms. */
public struct RawSpeech: Sendable {
    let samples: [Float]
    let frames: [Int]
    /** The seconds it took to make. */
    let took: Double

    public init(samples: [Float], frames: [Int64], took: Double = 0) throws {
        guard !samples.isEmpty, samples.count <= maxSamples, samples.allSatisfy(\.isFinite),
              frames.allSatisfy({ $0 >= 0 && $0 <= maxSamples / frameSamples }),
              frames.reduce(0, +) * Int64(frameSamples) == samples.count else { throw KokoroError.invalidOutput }
        self.samples = samples
        self.frames = frames.map(Int.init)
        self.took = took
    }
}

struct PacedSpeech {
    var samples: [Float] = []
    /** Where each spoken word of the piece starts. */
    var words: [(sample: Int, word: Int)] = []
}

/**
 Sets every rest from the punctuation. The model surrounds each piece with most of a second of silence and now and
 then stops between two words, which listeners hear as a halt in the middle of a sentence.
 */
struct SpeechPacing {
    private let samples: [Float]
    private let piece: SpeechPiece
    private let tokens: SpeechTokens
    private let speed: Float
    private let starts: [Int]
    private let said: [Int]

    init(_ speech: RawSpeech, piece: SpeechPiece, tokens: SpeechTokens, speed: Float) throws {
        guard speech.frames.count == tokens.ids.count else { throw KokoroError.invalidOutput }
        samples = speech.samples
        self.piece = piece
        self.tokens = tokens
        self.speed = speed
        starts = speech.frames.reduce(into: [0]) { $0.append($0[$0.count - 1] + $1 * frameSamples) }
        said = piece.indices.filter { !tokens.spans[$0].isEmpty }
    }

    func pace() -> PacedSpeech {
        let quiet = quietHops()
        guard let first = quiet.firstIndex(of: false), let last = quiet.lastIndex(of: false), !said.isEmpty else {
            return PacedSpeech()
        }
        let begin = max(0, first * hop - span(edgeBefore))
        let end = min(samples.count, (last + 1) * hop + span(edgeAfter))
        var output = PacedOutput(samples: samples, begin: begin, end: end)
        for edit in edits(runs(quiet).filter { $0.lowerBound > begin && $0.upperBound < end }) {
            output.rest(edit.run, length: edit.length)
        }
        let paced = output.finish(tail: finalRest())
        var latest = 0
        let words = said.map { word in
            latest = max(latest, output.position(starts[tokens.spans[word].lowerBound] - span(lag)))
            return (sample: min(latest, paced.count - 1), word: word)
        }
        return PacedSpeech(samples: paced, words: words)
    }

    private func span(_ milliseconds: Int) -> Int { milliseconds * (kokoroSampleRate / 1000) }

    /** Rests shorten as the voice speeds up. */
    private func rest(_ milliseconds: Int) -> Int { Int(Float(span(milliseconds)) / speed) }

    private func finalRest() -> Int {
        let last = piece.last?.rest ?? .none
        let wanted = last == .clause ? cutClause : last.pause.lowerBound
        return max(0, rest(wanted) - span(edgeBefore + edgeAfter))
    }

    private func quietHops() -> [Bool] {
        let levels = samples.withUnsafeBufferPointer { samples in
            (0..<(samples.count / hop)).map { index -> Float in
                var sum: Float = 0
                for at in (index * hop)..<((index + 1) * hop) { sum += samples[at] * samples[at] }
                return (sum / Float(hop)).squareRoot()
            }
        }
        // 35 dB below the loudest moment.
        let threshold = max((levels.max() ?? 0) * 0.0178, 0.0008)
        return levels.map { $0 < threshold }
    }

    private func runs(_ quiet: [Bool]) -> [Range<Int>] {
        var runs: [Range<Int>] = []
        var start: Int?
        for index in 0...quiet.count {
            let silent = index < quiet.count && quiet[index]
            if silent && start == nil { start = index }
            if !silent, let from = start {
                runs.append((from * hop)..<(index * hop))
                start = nil
            }
        }
        return runs
    }

    private func edits(_ runs: [Range<Int>]) -> [(run: Range<Int>, length: Int)] {
        // Next to a word as short as "it", two joins can find the same pause. The longer rest owns it.
        var rests: [Range<Int>: Rest] = [:]
        for (word, next) in zip(said, said.dropFirst()) {
            // Token lengths are only roughly in step with the sound.
            let from = starts[tokens.spans[word].upperBound] - span(80)
            let until = starts[tokens.spans[next].lowerBound] + span(80)
            var longest: Range<Int>?
            for run in runs where run.lowerBound < until && run.upperBound > from && run.count > longest?.count ?? 0 {
                longest = run
            }
            guard let run = longest else { continue }
            rests[run] = max(rests[run] ?? .none, piece[word..<next].map(\.rest).max() ?? .none)
        }
        return rests.map { (run: $0.key, length: wanted($0.key.count, $0.value)) }
            .filter { $0.length != $0.run.count }
            .sorted { $0.run.lowerBound < $1.run.lowerBound }
    }

    private func wanted(_ length: Int, _ rest: Rest) -> Int {
        if rest == .none && length <= self.rest(strayPause) { return length }
        return min(max(length, self.rest(rest.pause.lowerBound)), self.rest(rest.pause.upperBound))
    }
}

/** Copies speech while shortening or lengthening the quiet parts, and remembers where each sample went. */
private struct PacedOutput {
    let samples: [Float]
    let begin: Int
    let end: Int
    private var result: [Float] = []
    /** From `from` on, samples are played `by` later than they were. Those since `cut` are gone. */
    private var moves: [(cut: Int, from: Int, by: Int)] = []
    private var from: Int

    init(samples: [Float], begin: Int, end: Int) {
        self.samples = samples
        self.begin = begin
        self.end = end
        from = begin
    }

    mutating func rest(_ run: Range<Int>, length: Int) {
        let kept = min(length, run.count) / 2
        copy(until: run.lowerBound + kept)
        result += [Float](repeating: 0, count: max(0, length - 2 * kept))
        from = run.upperBound - kept
        moves.append((run.lowerBound + kept, from, result.count - (from - begin)))
    }

    mutating func finish(tail: Int) -> [Float] {
        copy(until: end)
        return result + [Float](repeating: 0, count: tail)
    }

    func position(_ sample: Int) -> Int {
        guard let move = moves.last(where: { $0.cut <= sample }) else { return max(0, sample - begin) }
        return max(sample, move.from) - begin + move.by
    }

    /** Copies up to a sample, fading both ends so that a cut never clicks. */
    private mutating func copy(until: Int) {
        var part = Array(samples[from..<until])
        let length = min(fade, part.count / 2)
        for index in 0..<length {
            let gain = Float(index) / Float(length)
            part[index] *= gain
            part[part.count - 1 - index] *= gain
        }
        result += part
    }
}
