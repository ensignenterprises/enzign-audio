import Foundation

/** The model speaks about 200 words a minute, which is hurried for a book. At 1x we ask for a calmer voice. */
public let bookPace: Float = 0.9

/** Speech with the place in the book where each of its words starts. */
public struct NarratedSpeech: Sendable {
    public struct Word: Equatable, Sendable {
        public let sample: Int
        public let place: ReaderPosition
    }

    public let samples: [Float]
    public let words: [Word]
    /** The seconds it took to make. */
    let took: Double

    public init(samples: [Float], words: [Word], took: Double = 0) {
        self.samples = samples
        self.words = words
        self.took = took
    }
}

/** Words to synthesize in one go. */
public struct NarrationPiece: Sendable {
    let words: SpeechPiece
    let places: [ReaderPosition]

    public func tokens(_ vocabulary: [Character: Int64]) -> SpeechTokens { SpeechTokens(words, vocabulary: vocabulary) }

    public func paced(_ speech: RawSpeech, tokens: SpeechTokens, speed: Float) throws -> NarratedSpeech {
        let paced = try SpeechPacing(speech, piece: words, tokens: tokens, speed: speed).pace()
        let words = paced.words.map { NarratedSpeech.Word(sample: $0.sample, place: places[$0.word]) }
        return NarratedSpeech(samples: paced.samples, words: words, took: speech.took)
    }
}

/** Walks through a book and decides what the natural voice says next. */
public struct NarrationScript: Sendable {
    public enum Step: Sendable {
        case speak(NarrationPiece)
        /** A passage in another language, which a system voice reads. */
        case foreign(ReaderPosition, language: String)
        case end
    }

    private let index: ReaderWordIndex
    private let pronunciation: EnglishPronunciation
    private let language: @Sendable (String) -> String?
    private var upcoming: ReaderPosition?
    private var plan = SpeechPlan()
    private var ready: [SpeechPiece] = []
    private var last: Step = .end
    private var finished = false
    /** Word offsets count through the whole reading, because short passages share a piece. */
    private var places: [Int: ReaderPosition] = [:]
    private var count = 0

    public init(_ index: ReaderWordIndex, from start: ReaderPosition, pronunciation: EnglishPronunciation,
                language: @escaping @Sendable (String) -> String?) {
        self.index = index
        self.pronunciation = pronunciation
        self.language = language
        upcoming = start
    }

    public mutating func next() -> Step {
        while ready.isEmpty && !finished { prepare() }
        guard !ready.isEmpty else { return last }
        let piece = ready.removeFirst()
        return .speak(NarrationPiece(words: piece, places: piece.map { places.removeValue(forKey: $0.offset) ?? ReaderPosition() }))
    }

    private mutating func prepare() {
        guard let at = upcoming else { return finish(.end) }
        let passage = index.passage(at: at)
        upcoming = passage.next
        guard let start = passage.startCharacter else { return }
        if let language = language((passage.text as NSString).substring(from: start)) {
            return finish(.foreign(at, language: language))
        }
        let words = pronunciation.words(passage.text).filter { $0.offset >= start }
        for (position, word) in words.enumerated() {
            var word = word
            places[count] = passage.place(word.offset)
            word.offset = count
            if position == words.count - 1 { word.rest = passage.endsSection ? .heading : .paragraph }
            count += 1
            ready += plan.add(word)
        }
    }

    private mutating func finish(_ step: Step) {
        ready += plan.finish()
        last = step
        finished = true
    }
}
