import Foundation

/** How long the voice rests after a word. */
enum Rest: Int, Comparable, Sendable {
    case none, clause, sentence, paragraph, heading

    static func < (left: Rest, right: Rest) -> Bool { left.rawValue < right.rawValue }
}

public struct SpeechWord: Sendable {
    var offset: Int
    var phones: String
    let lead: String
    let after: String
    var rest: Rest
    /** Spoken as one with the word before, like the halves of "well-known". */
    let glued: Bool
    /** A long sentence without punctuation can break before this word. */
    let joiner: Bool

    var sounds: String { lead + phones + after }
}

/** The words of a passage and what stands between them. Offsets count UTF-16 units, as the reader does. */
struct PassageText {
    let ranges: [NSRange]
    let raw: [String]
    let plain: [String]
    private let text: NSString

    init(_ string: String) {
        let text = string as NSString
        self.text = text
        ranges = readerWords(string)
        raw = ranges.map(text.substring)
        plain = raw.map(plainWord)
    }

    func gap(_ after: Int) -> String {
        guard ranges.indices.contains(after) else { return "" }
        let start = NSMaxRange(ranges[after])
        let end = after + 1 < ranges.count ? ranges[after + 1].location : text.length
        return text.substring(with: NSRange(location: start, length: end - start))
    }

    func before(_ word: Int) -> String {
        let start = word == 0 ? 0 : NSMaxRange(ranges[word - 1])
        return text.substring(with: NSRange(location: start, length: ranges[word].location - start))
    }

    func word(_ index: Int) -> String? { plain.indices.contains(index) ? plain[index] : nil }

    func isNumber(_ index: Int) -> Bool { word(index).map { !$0.isEmpty && $0.allSatisfy(isDigit) } == true }

    func isUpper(_ index: Int) -> Bool {
        guard raw.indices.contains(index), raw[index].count > 1 else { return false }
        return !raw[index].contains(where: \.isLowercase) && raw[index].contains(where: \.isLetter)
    }

    func startsUpper(_ index: Int) -> Bool { raw.indices.contains(index) && raw[index].first?.isUppercase == true }

    func startsLower(_ index: Int) -> Bool { raw.indices.contains(index) && raw[index].first?.isLowercase == true }
}

private let superscripts: Set<Character> = Set("¹²³⁰⁴⁵⁶⁷⁸⁹")
private let folded: [Character: String] = [
    "æ": "ae", "œ": "oe", "ø": "o", "ł": "l", "ß": "ss", "đ": "d", "ð": "th", "þ": "th", "ı": "i",
]

/** The two numbers of a sign like "⅜", or nil for another character. */
func fractionSign(_ sign: Character) -> (high: String, low: String)? {
    let parts = String(sign).decomposedStringWithCompatibilityMapping.components(separatedBy: "\u{2044}")
    guard parts.count == 2, parts.allSatisfy({ !$0.isEmpty && $0.allSatisfy(isDigit) }) else { return nil }
    return (parts[0], parts[1])
}

/** The letters that belong to a script, which the ones in a formula don't. */
private func scriptLetters(_ text: String) -> [Unicode.Scalar] {
    text.unicodeScalars.filter {
        $0.properties.isAlphabetic && !(0x2100...0x214F).contains($0.value) && !(0x1D400...0x1D7FF).contains($0.value)
    }
}

/** Whether an English voice would leave out so much that reading on makes no sense. A lone π can be passed over. */
public func needsItsOwnVoice(_ text: String) -> Bool {
    !isMostlyLatin(text) && scriptLetters(text).filter { !isLatin($0) }.count > 20
}

private func isLatin(_ letter: Unicode.Scalar) -> Bool {
    letter.value < 0x250 || (0x1E00...0x1EFF).contains(letter.value)
}

/** Whether a voice for English could at least try to read a text. */
public func isMostlyLatin(_ text: String) -> Bool {
    let letters = scriptLetters(text)
    return letters.filter(isLatin).count * 2 >= letters.count
}

/** Lower case, without accents or footnote numbers. Empty for a word English has no letters for. */
func plainWord(_ raw: String) -> String {
    if let last = raw.last, fractionSign(last) != nil { return raw }
    let word = raw.replacingOccurrences(of: "’", with: "'").lowercased().filter { !superscripts.contains($0) }
    let letters = word.map { folded[$0] ?? String($0) }.joined()
    let kept = letters.decomposedStringWithCompatibilityMapping.lowercased().unicodeScalars.filter {
        ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "'"
    }
    return String(String.UnicodeScalarView(kept)).trimmingCharacters(in: CharacterSet(charactersIn: "'"))
}
