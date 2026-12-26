import Foundation

// Lengths are in model tokens, about 17 to a second of speech. The voices sound best at 100 to 200, sound flat
// below 20 and rush above 400.
private let fullPiece = 180
private let longestPiece = 280
private let shortPiece = 60
private let firstPiece = 110
private let leastPiece = 35

/** Words that the model speaks in one go. */
typealias SpeechPiece = [SpeechWord]

/**
 Groups words so that the voice never stops inside a phrase. Sentences stay whole and short ones share a piece.
 Only a very long sentence is divided, at the punctuation nearest its middle.

 The first pieces are short and grow, because each has to be ready before the one in front of it ends. A chapter
 often starts with two words and then a very long sentence.
 */
struct SpeechPlan {
    private var piece: SpeechPiece = []
    private var sentence: SpeechPiece = []
    private var planned = 0

    /** How long the next piece may be while little speech is ready. */
    private var allowed: Int { planned == 0 ? firstPiece : min(max(planned * 3 / 2, shortPiece), longestPiece) }

    /** Takes the next word and returns the pieces it completes. */
    mutating func add(_ word: SpeechWord) -> [SpeechPiece] {
        sentence.append(word)
        guard word.rest >= .sentence else { return [] }
        defer { sentence = [] }
        return take(sentence)
    }

    mutating func finish() -> [SpeechPiece] {
        let last = sentence.isEmpty ? [] : take(sentence)
        defer { piece = []; sentence = [] }
        return piece.isEmpty ? last : last + [piece]
    }

    private mutating func take(_ sentence: SpeechPiece) -> [SpeechPiece] {
        var ready: [SpeechPiece] = []
        if !piece.isEmpty && (planned == 0 || !fits(sentence)) {
            ready.append(piece)
            planned += cost(piece)
            piece = []
        }
        var left = sentence
        while piece.isEmpty && allowed < longestPiece && cost(left) > allowed, let clause = firstClause(left, atMost: allowed) {
            ready.append(clause)
            planned += cost(clause)
            left.removeFirst(clause.count)
        }
        if cost(left) > longestPiece {
            planned += cost(left)
            return ready + divide(left)
        }
        piece += left
        return ready
    }

    private func fits(_ sentence: SpeechPiece) -> Bool {
        let length = cost(piece)
        let rest = piece.last?.rest ?? .none
        return rest != .heading && length + cost(sentence) <= min(allowed, fullPiece) &&
            (rest != .paragraph || length < shortPiece)
    }
}

private func cost(_ words: SpeechPiece) -> Int { words.reduce(0) { $0 + $1.sounds.count + ($1.glued ? 0 : 1) } }

/** As much of a sentence as allowed, up to a mark, or the first part that ends with one. */
private func firstClause(_ sentence: SpeechPiece, atMost most: Int) -> SpeechPiece? {
    let total = cost(sentence)
    var length = 0
    var best = 0
    for at in 1..<max(1, sentence.count) {
        length += cost([sentence[at - 1]])
        // The rest has to be worth a piece of its own.
        let ends = sentence[at - 1].rest >= .clause && length >= leastPiece && total - length >= leastPiece
        if ends && length <= (best == 0 ? longestPiece : most) { best = at }
    }
    return best > 0 ? Array(sentence[..<best]) : nil
}

private func divide(_ sentence: SpeechPiece) -> [SpeechPiece] {
    let total = cost(sentence)
    if total <= longestPiece || sentence.count < 2 { return [sentence] }
    var before = 0
    var best = sentence.count / 2
    var lowest = Int.max
    for at in 1..<sentence.count {
        before += cost([sentence[at - 1]])
        if sentence[at].glued || before < leastPiece || total - before < leastPiece { continue }
        let awkwardness = abs(before - total / 2) + breakCost(sentence[at - 1], sentence[at])
        if awkwardness < lowest {
            lowest = awkwardness
            best = at
        }
    }
    return divide(Array(sentence[..<best])) + divide(Array(sentence[best...]))
}

private func breakCost(_ left: SpeechWord, _ right: SpeechWord) -> Int {
    if left.after.contains(where: { ";:—".contains($0) }) { return 0 }
    if left.rest > .none { return 25 }
    return right.joiner ? 120 : 200
}

/** The model's input for a piece, with where each word's sounds begin and end in it. */
public struct SpeechTokens: Sendable {
    public let ids: [Int64]
    let spans: [Range<Int>]

    init(_ piece: SpeechPiece, vocabulary: [Character: Int64]) {
        var ids: [Int64] = [0]
        spans = piece.map { word in
            if ids.count > 1 && !word.glued && !word.sounds.isEmpty { ids += [vocabulary[" "]].compactMap { $0 } }
            ids += word.lead.compactMap { vocabulary[$0] }
            let start = ids.count
            ids += word.phones.compactMap { vocabulary[$0] }
            let end = ids.count
            ids += word.after.compactMap { vocabulary[$0] }
            return start..<end
        }
        self.ids = ids + [0]
    }
}
