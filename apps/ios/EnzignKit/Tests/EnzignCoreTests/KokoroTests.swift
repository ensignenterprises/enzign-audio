import Foundation
import XCTest
@testable import EnzignCore

final class KokoroTests: XCTestCase {
    private let pronunciation = EnglishPronunciation(lexicon: [
        "doctor": "dˈɑktəɹ", "wren": "ɹˈɛn", "article": "ˈɑɹtɪkəl", "she": "ʃˈi", "has": "hˈæz", "it": "ˈɪt",
        "twelve": "twˈɛlv", "dollars": "dˈɑləɹz", "fifty": "fˈɪfti", "cents": "sˈɛnts", "twenty": "twˈɛnti",
        "first": "fˈɜɹst", "three": "θɹˈi", "point": "pˈYnt", "one": "wˈʌn", "four": "fˈɔɹ", "vashley": "vˈæʃli",
    ])

    func testSyntheticPronunciationAndDisplayedOffsets() throws {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { root.deleteLastPathComponent() }
        let fixture = root.appendingPathComponent("tests/fixtures/kokoro-pronunciation.tsv")
        for row in try String(contentsOf: fixture, encoding: .utf8).split(whereSeparator: \.isNewline) {
            let parts = row.split(separator: "\t")
            let text = String(parts[0])
            let ranges = readerWords(text)
            let actual = try ranges.indices.map {
                let word = try pronunciation.word(at: $0, in: text as NSString, ranges: ranges)
                return "\(word.offset):\(word.phones)\(word.after)"
            }.joined(separator: "|")
            XCTAssertEqual(actual, String(parts[1]), text)
        }
    }

    func testBritishPronunciationsOverrideTheCommonDictionary() throws {
        let british = EnglishPronunciation(
            lexicon: ["car": "kˈɑɹ", "blue": "blˈu"],
            regionalLexicon: ["car": "kˈɑː"]
        )
        let text = "blue car"
        let ranges = readerWords(text)
        let spoken = try ranges.indices.map { try british.word(at: $0, in: text as NSString, ranges: ranges).phones }
        XCTAssertEqual(spoken, ["blˈu", "kˈɑː"])
    }

    func testTimingIncludesBoundaryFramesAndSkipsSilentWords() throws {
        let input = KokoroInput(ids: [0, 1, 2, 3, 4, 0], offsets: [-1, 0, -1, 4, 8, -1])
        let samples = [Float](repeating: 0, count: 4800)
        let audio = try alignKokoro(input, samples: samples, frames: [2, 1, 1, 0, 3, 1])
        XCTAssertEqual(audio.words, [KokoroBoundary(sample: 1200, offset: 0), KokoroBoundary(sample: 2400, offset: 8)])
        XCTAssertThrowsError(try alignKokoro(input, samples: samples, frames: [8]))
        XCTAssertThrowsError(try alignKokoro(input, samples: [0], frames: [2, 1, 1, 0, 3, 1]))
    }

    func testUnsupportedScriptRoutesToFallback() {
        let text = "你好"
        XCTAssertThrowsError(try pronunciation.word(at: 0, in: text as NSString, ranges: readerWords(text)))
    }
}
