import Foundation
import XCTest
@testable import EnzignCore

final class KokoroTests: XCTestCase {
    private static let root: URL = {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { root.deleteLastPathComponent() }
        return root
    }()
    private static let rows = try! String(
        contentsOf: root.appendingPathComponent("tests/fixtures/kokoro-pronunciation.tsv"), encoding: .utf8
    ).split(separator: "\n").filter { !$0.hasPrefix("#") }.map { $0.components(separatedBy: "\t") }
    private static let tables = try! EnglishTables(
        String(contentsOf: root.appendingPathComponent("tools/kokoro-english.tsv"), encoding: .utf8)
    )

    private static func dictionary(_ kind: String) -> SoundTable {
        SoundTable(Dictionary(uniqueKeysWithValues: rows.filter { $0[0] == kind }.map { ($0[1], $0[2]) }))
    }

    private let english = EnglishPronunciation(EnglishSounds(tables: tables, lexicon: dictionary("word")))

    func testWordsSoundTheSameInBothLanguagesOfTheApps() {
        let british = EnglishPronunciation(EnglishSounds(
            tables: Self.tables, lexicon: Self.dictionary("word"), regional: Self.dictionary("word-uk")
        ))
        let spoken = Self.rows.filter { $0[0] == "us" || $0[0] == "uk" }
        XCTAssertGreaterThan(spoken.count, 15)
        for row in spoken {
            let actual = (row[0] == "uk" ? british : english).words(row[1]).map { word in
                let rest = word.rest == .none ? "" : word.rest == .clause ? "/" : "//"
                return "\(word.offset)\(word.glued ? "+" : ":")\(word.sounds)\(rest)"
            }.joined(separator: " ")
            XCTAssertEqual(actual, row[2], row[1])
        }
    }

    func testDictionaryFindsEveryWordInItsFile() {
        let words = Dictionary(uniqueKeysWithValues: ["a", "an", "ant", "don't", "zebra", "zoo"].map { ($0, "<\($0)>") })
        let table = SoundTable(words)
        for (word, sounds) in words { XCTAssertEqual(table[word], sounds) }
        for word in ["", "aa", "ants", "don", "zz"] { XCTAssertNil(table[word], word) }
        XCTAssertNil(SoundTable(Data())["a"])
    }

    func testSentencesStayWholeAndShortOnesShareAPiece() {
        let text = String(repeating: "The bell rang early. ", count: 12) + "It rang again and again until the whole town was awake."
        let pieces = pieces(text)
        XCTAssertTrue((2...5).contains(pieces.count))
        XCTAssertTrue(pieces.allSatisfy { $0.last!.rest >= .sentence })
    }

    func testTheFirstPiecesAreShortAndGrow() {
        var title = english.words("Chapter One")
        title[1].rest = .heading
        let text = "The bell rang over the town, " +
            String(repeating: "and people came to the road to see it, ", count: 20) + "and went."
        var plan = SpeechPlan()
        let pieces = (title + english.words(text)).flatMap { plan.add($0) } + plan.finish()
        let lengths = pieces.map { $0.reduce(0) { $0 + $1.sounds.count + 1 } }
        XCTAssertLessThan(lengths[0], 30)
        XCTAssertTrue((35...75).contains(lengths[1]) && (lengths[1]...130).contains(lengths[2]), "\(lengths)")
        XCTAssertGreaterThan(lengths.max()!, 150)
    }

    func testAVeryLongSentenceIsDividedAtItsPunctuation() {
        let text = "The bell rang over the town and the river, " +
            String(repeating: "and the people came out to the road to see it, ", count: 12) + "and it was gone."
        let pieces = pieces(text)
        XCTAssertGreaterThan(pieces.count, 2)
        XCTAssertTrue(pieces.dropLast().allSatisfy { $0.last!.rest == .clause })
        XCTAssertEqual(pieces.flatMap { $0 }.map(\.offset), english.words(text).map(\.offset))
    }

    func testALateFirstMarkNeverMakesAnOverlongPiece() {
        let clause = [String](repeating: "the bell rang over the town and the river", count: 14).joined(separator: " ")
        let pieces = pieces(clause + ", and the people came out to the road to see what the noise was about.")
        XCTAssertGreaterThan(pieces.count, 3)
        XCTAssertTrue(pieces.allSatisfy { $0.reduce(0) { $0 + $1.sounds.count + 1 } <= 281 })
    }

    func testRestsFollowThePunctuationAndNotTheModel() throws {
        // Like the model: 300 ms before the piece, 450 ms after it, and a stray 400 ms inside the first sentence.
        let rests: [Rest] = [.none, .clause, .sentence, .paragraph]
        let piece = rests.enumerated().map {
            SpeechWord(offset: $0.offset, phones: "a", lead: "", after: "", rest: $0.element, glued: false, joiner: false)
        }
        let vocabulary: [Character: Int64] = ["a": 1, " ": 2]
        let tokens = SpeechTokens(piece, vocabulary: vocabulary)
        let speech = try sound([300, 500, 400, 500, 600, 500, 100, 500, 450])
        let paced = try SpeechPacing(speech, piece: piece, tokens: tokens, speed: 1).pace()
        let quiet = quietParts(paced.samples)
        XCTAssertEqual(quiet.count, 4)
        for (length, expected) in zip(quiet, [90, 260, 350, 620]) { XCTAssertEqual(Double(length), Double(expected), accuracy: 10) }
        XCTAssertEqual(paced.words.map(\.word), [0, 1, 2, 3])
        for (at, _) in paced.words.dropFirst() {
            // A mark comes just before its sound, because the model's own clock runs behind.
            XCTAssertTrue(isLoud(paced.samples, at + 1700))
            XCTAssertFalse(isLoud(paced.samples, at + 700))
        }
        let fast = try SpeechPacing(speech, piece: piece, tokens: tokens, speed: 2).pace()
        XCTAssertEqual(Double(quietParts(fast.samples).last!), 295, accuracy: 10)
    }

    func testAWordTooLongForTheModelIsSaidInParts() {
        let words = english.words("The number is \(String(repeating: "7", count: 300)), and the end.")
        XCTAssertTrue(words.allSatisfy { $0.phones.count <= 100 })
        XCTAssertGreaterThan(words.filter { $0.offset == 14 }.count, 5)
        XCTAssertEqual(words.last { $0.offset == 14 }?.after, ",")
    }

    func testAPauseAfterAVeryShortWordKeepsItsLength() throws {
        // "Do it. He": the word before "it" ends close enough to find the pause after it.
        let piece = [Rest.none, .sentence, .paragraph].map {
            SpeechWord(offset: 0, phones: "a", lead: "", after: "", rest: $0, glued: false, joiner: false)
        }
        let tokens = SpeechTokens(piece, vocabulary: ["a": 1, " ": 2])
        let speech = try sound([300, 500, 25, 75, 400, 500, 450])
        let paced = try SpeechPacing(speech, piece: piece, tokens: tokens, speed: 1).pace()
        XCTAssertEqual(Double(quietParts(paced.samples)[0]), 400, accuracy: 10)
        let fast = try SpeechPacing(speech, piece: piece, tokens: tokens, speed: 2).pace()
        XCTAssertTrue((175...235).contains(quietParts(fast.samples)[0]))
    }

    func testOtherScriptsAreRecognized() {
        XCTAssertTrue(isMostlyLatin("The Greek word λόγος means more than a word."))
        XCTAssertTrue(isMostlyLatin("1984"))
        XCTAssertTrue(isMostlyLatin("𝐸 = 𝑚𝑐²"))
        XCTAssertFalse(isMostlyLatin("அந்த மணி ஒலித்தது."))
        XCTAssertFalse(needsItsOwnVoice("π"))
        XCTAssertFalse(needsItsOwnVoice("Equation ABC αβγδεζηθικλμν"))
        XCTAssertTrue(needsItsOwnVoice("அந்த மணி ஒலித்தது. அவர்கள் எழுந்தார்கள்."))
    }

    func testInvalidSoundIsRejected() {
        XCTAssertThrowsError(try RawSpeech(samples: [Float](repeating: 0, count: 1200), frames: [1]))
        XCTAssertThrowsError(try RawSpeech(samples: [Float](repeating: .nan, count: 600), frames: [1]))
    }

    func testScriptGivesEveryWordItsPlaceAndStopsAtAnotherLanguage() throws {
        let index = ReaderWordIndex(chapters: [
            ReaderChapter(title: "Chapter One", blocks: [
                "The bell rang over the town and all of", "the people came out to see it.", "", "Bonjour.", "It rang again.",
            ]),
        ])
        let language: @Sendable (String) -> String? = { $0.hasPrefix("Bonjour") ? "fr" : nil }
        var script = NarrationScript(index, from: ReaderPosition(chapter: 0, block: -1), pronunciation: english, language: language)
        var places: [ReaderPosition] = []
        var last = script.next()
        while case .speak(let piece) = last {
            places += piece.places
            last = script.next()
        }
        guard case .foreign(let at, "fr") = last else { return XCTFail("\(last)") }
        XCTAssertEqual(at.block, 3)
        XCTAssertEqual(places.map(\.block), [-1, -1] + [Int](repeating: 0, count: 9) + [Int](repeating: 1, count: 7))
        XCTAssertEqual(places.map(\.offset), Array(0...1) + Array(0...8) + Array(0...6))

        script = NarrationScript(index, from: ReaderPosition(chapter: 0, block: 1, offset: 2), pronunciation: english, language: language)
        guard case .speak(let piece) = script.next() else { return XCTFail("Nothing to read") }
        XCTAssertEqual(piece.places.first, ReaderPosition(chapter: 0, block: 1, offset: 2))
    }

    @MainActor
    func testQueueKeepsItsOrderAndReportsHowItEnded() async throws {
        let (stream, continuation) = AsyncStream<SpeechQueue.Item>.makeStream()
        let queue = SpeechQueue(prepare: {
            for await item in stream { return item }
            throw KokoroError.noAudio
        }, hasRoom: { $0 < 1 })
        XCTAssertNil(try queue.next())
        let second = kokoroSampleRate
        for place in 0..<3 {
            continuation.yield(.speech(NarratedSpeech(
                samples: [Float](repeating: 0, count: second), words: [.init(sample: 0, place: ReaderPosition(offset: place))]
            )))
        }
        for expected in 0..<3 {
            while queue.reserve == 0 { try await Task.sleep(for: .milliseconds(5)) }
            XCTAssertEqual(queue.reserve, 1)
            XCTAssertNil(queue.ending)
            XCTAssertEqual(try queue.next()?.words.first?.place.offset, expected)
        }
        continuation.finish()
        await queue.finish()
        XCTAssertThrowsError(try queue.next()) { XCTAssertEqual($0 as? KokoroError, .noAudio) }
    }

    @MainActor
    func testASlowDeviceGetsAheadBeforeItStarts() async throws {
        XCTAssertTrue(canStart(ready: 2, took: 0.6))
        XCTAssertFalse(canStart(ready: 2, took: 1.4))
        XCTAssertTrue(canStart(ready: 6, took: 9))
        XCTAssertFalse(canStart(ready: 0, took: 0))
        // Pieces that make exactly 6 s, which fractions of a second don't add up to.
        let (queue, pieces) = slowQueue()
        for count in [39_120, 57_600] { pieces.yield(count) }
        try await eventually { queue.reserve > 4 }
        XCTAssertNil(try queue.next())
        pieces.yield(47_280)
        try await eventually { queue.reserve == 6 }
        XCTAssertEqual(try queue.next()?.samples.count, 39_120)
        XCTAssertNil(queue.ending)
        queue.cancel()
    }

    @MainActor
    func testAShortTextHasNothingToGetAheadOf() async throws {
        let (queue, pieces) = slowQueue()
        pieces.yield(2 * kokoroSampleRate)
        try await eventually { queue.reserve == 2 }
        XCTAssertNil(try queue.next())
        pieces.finish()
        try await eventually { try queue.next() != nil }
        XCTAssertNotNil(queue.ending)
    }

    /** Each number is a piece of so many samples, which took 0.7 of its length to make. */
    @MainActor
    private func slowQueue() -> (SpeechQueue, AsyncStream<Int>.Continuation) {
        let (stream, continuation) = AsyncStream<Int>.makeStream()
        let queue = SpeechQueue(prepare: {
            for await count in stream {
                let took = 0.7 * Double(count) / Double(kokoroSampleRate)
                return .speech(NarratedSpeech(samples: [Float](repeating: 0, count: count), words: [], took: took))
            }
            return .end
        }, hasRoom: { _ in true })
        return (queue, continuation)
    }

    @MainActor
    private func eventually(_ holds: () throws -> Bool) async throws {
        for _ in 0..<1000 {
            if try holds() { return }
            try await Task.sleep(for: .milliseconds(5))
        }
        XCTFail("Nothing happened for 5 s")
    }

    func testReserveFillsInBurstsAndRestsWhenWarm() {
        var reserve = SpeechReserve()
        XCTAssertTrue(reserve.hasRoom(50, warm: false))
        XCTAssertFalse(reserve.hasRoom(60, warm: false))
        XCTAssertFalse(reserve.hasRoom(50, warm: false))
        XCTAssertTrue(reserve.hasRoom(39, warm: false))
        XCTAssertFalse(reserve.hasRoom(25, warm: true))
        XCTAssertTrue(reserve.hasRoom(10, warm: true))
    }

    func testOnlyAVoiceThatKeepsStoppingIsTooSlow() throws {
        var patience = SpeechPatience()
        patience.spoke(30 * kokoroSampleRate)
        try patience.waited(7 * kokoroSampleRate)
        XCTAssertThrowsError(try patience.waited(2 * kokoroSampleRate)) { XCTAssertEqual($0 as? KokoroError, .tooSlow) }
    }

    func testVoiceAndBookResetOnlyTransientModelFailures() {
        var availability = KokoroAvailability.ready
        availability.recordFailure(KokoroError.noAudio)
        XCTAssertEqual(availability, .retryOnNewSelection)
        availability.resetTransientFailure()
        XCTAssertEqual(availability, .ready)

        availability.recordFailure(KokoroError.invalidModel)
        availability.resetTransientFailure()
        XCTAssertEqual(availability, .invalidModel)
    }

    private func pieces(_ text: String) -> [SpeechPiece] {
        var plan = SpeechPlan()
        return english.words(text).flatMap { plan.add($0) } + plan.finish()
    }

    /** Alternates silence and a tone, beginning and ending with silence. Each part is one token. */
    private func sound(_ milliseconds: [Int]) throws -> RawSpeech {
        let step = 2 * Float.pi * 200 / Float(kokoroSampleRate)
        var samples: [Float] = []
        for (part, length) in milliseconds.enumerated() {
            for at in 0..<(length * 24) { samples.append(part % 2 == 0 ? 0 : 0.4 * sin(step * Float(at))) }
        }
        return try RawSpeech(samples: samples, frames: milliseconds.map { Int64($0 / 25) })
    }

    private func isLoud(_ samples: [Float], _ at: Int) -> Bool { samples[(at - 60)...(at + 60)].contains { $0 > 0.05 } }

    /** The silences in a sound that are longer than a wave, in milliseconds. */
    private func quietParts(_ samples: [Float]) -> [Int] {
        var parts: [Int] = []
        var quiet = 0
        for sample in samples + [1] {
            if abs(sample) <= 0.01 {
                quiet += 1
            } else {
                if quiet > 1000 { parts.append(quiet / 24) }
                quiet = 0
            }
        }
        return parts
    }
}
