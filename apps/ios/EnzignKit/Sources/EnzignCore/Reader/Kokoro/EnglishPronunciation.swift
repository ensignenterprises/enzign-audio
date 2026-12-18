import Foundation

struct KokoroWord {
    let offset: Int
    let phones: String
    let after: String
    var sentenceEnd: Bool { after.contains { ".!?…".contains($0) } }
}

public enum KokoroError: Error {
    case unsupportedText, invalidOutput, tooSlow, noAudio, invalidModel
}

public struct EnglishPronunciation: Sendable {
    private let lexicon: [String: String]
    private let regionalLexicon: [String: String]

    public init(lexicon: [String: String], regionalLexicon: [String: String] = [:]) {
        self.lexicon = lexicon
        self.regionalLexicon = regionalLexicon
    }

    private func known(_ word: String) -> String? { regionalLexicon[word] ?? lexicon[word] }

    func word(at index: Int, in text: NSString, ranges: [NSRange]) throws -> KokoroWord {
        let range = ranges[index]
        let raw = text.substring(with: range)
        let word = plain(raw)
        let previous = index > 0 ? ranges[index - 1] : nil
        let next = index + 1 < ranges.count ? ranges[index + 1] : nil
        let end = NSMaxRange(range)
        let gap = text.substring(with: NSRange(location: end, length: (next?.location ?? text.length) - end))
        let before = previous.map {
            let start = NSMaxRange($0)
            return text.substring(with: NSRange(location: start, length: range.location - start))
        }
        let title = gap.hasPrefix(".") ? Self.titles[word] : nil
        let initial = raw.count == 1 && raw.first?.isUppercase == true && gap.hasPrefix(".")
            ? word.first.flatMap { Self.alphabet[$0] } : nil
        let decimal = word.allSatisfy(\.isNumber) && gap == "." &&
            next.map { text.substring(with: $0).allSatisfy(\.isNumber) } == true
        let expansion = spokenWords(text: text, range: range, word: word, before: before, title: title)
        let prevWord = previous.map { plain(text.substring(with: $0)) }
        let nextWord = next.map { plain(text.substring(with: $0)) }
        let phones = try initial ?? expansion.map { term in
            if let phones = contextual(term, previous: prevWord, next: nextWord) { return phones }
            return try pronounce(term)
        }.joined(separator: " ")
        let prosody = title != nil || initial != nil || decimal ? "" : punctuation(gap)
        return KokoroWord(offset: range.location, phones: phones, after: prosody)
    }

    private func spokenWords(text: NSString, range: NSRange, word: String, before: String?, title: String?) -> [String] {
        if let title { return [title] }
        let digits = String(word.prefix(while: { "0123456789".contains($0) }))
        if digits.isEmpty { return [word] }
        let suffix = String(word.dropFirst(digits.count))
        if ordinalSuffixes.contains(suffix) { return ordinal(digits) }
        if !suffix.isEmpty { return [word] }
        if range.location > 0 && text.character(at: range.location - 1) == 36 {
            return cardinal(digits) + [Int(digits) == 1 ? "dollar" : "dollars"]
        }
        if before == "." {
            let rest = text.substring(to: range.location - 1)
            if rest.range(of: #"\$[0-9]+$"#, options: .regularExpression) != nil && digits.count == 2 {
                return cardinal(digits) + [digits == "01" ? "cent" : "cents"]
            }
            if rest.last?.isNumber == true {
                return ["point"] + digits.compactMap(\.wholeNumberValue).map { smallNumbers[$0] }
            }
        }
        return cardinal(digits)
    }

    private func pronounce(_ word: String) throws -> String {
        guard !word.isEmpty, word.count <= 256, word.allSatisfy({ Self.ascii.contains($0) || "0123456789'".contains($0) }) else {
            throw KokoroError.unsupportedText
        }
        if let phones = known(word) { return phones }
        for (suffix, ending) in Self.inflections where word.hasSuffix(suffix) {
            let stem = String(word.dropLast(suffix.count))
            guard let phones = known(stem) ?? known(stem + "e"), let last = phones.last else { continue }
            switch suffix {
            case "s", "'s":
                return phones + ("sʃzʒʧʤ".contains(last) ? "ɪz" : "ptkfθ".contains(last) ? "s" : "z")
            case "ed":
                return phones + ("td".contains(last) ? "ɪd" : "pkfθsʃʧ".contains(last) ? "t" : "d")
            default:
                return phones + ending
            }
        }
        if word.count >= 6 {
            for index in 3...(word.count - 3) {
                if let left = known(String(word.prefix(index))), let right = known(String(word.dropFirst(index))) {
                    return left + right
                }
            }
        }
        return try letterSounds(word)
    }

    private func letterSounds(_ word: String) throws -> String {
        let letters = Array(word)
        if !letters.contains(where: Self.vowels.contains) || letters.contains(where: \.isNumber) {
            let spelling = letters.compactMap { letter in
                if let digit = letter.wholeNumberValue { return lexicon[smallNumbers[digit]] }
                return Self.alphabet[letter]
            }.joined(separator: " ")
            guard !spelling.isEmpty else { throw KokoroError.unsupportedText }
            return spelling
        }
        let silentE = letters.count > 3 && letters.last == "e" && !Self.vowels.contains(letters[letters.count - 2])
        var result = ""
        var stressed = false
        var at = 0
        while at < letters.count - (silentE ? 1 : 0) {
            let letter = letters[at]
            let next = at + 1 < letters.count ? letters[at + 1] : " "
            let rule = Self.rules.first { letters[at...].starts(with: $0.0) }
            let phone: String
            if let rule { phone = rule.1 }
            else if letter == "c" && "eiy".contains(next) { phone = "s" }
            else if letter == "g" && "eiy".contains(next) { phone = "ʤ" }
            else if letter == "y" && at > 0 { phone = "i" }
            else if silentE && at == letters.count - 3 { phone = Self.longVowels[letter] ?? Self.letters[letter] ?? "" }
            else { phone = Self.letters[letter] ?? "" }
            if !stressed && phone.first.map({ Self.vowelPhones.contains($0) }) == true {
                result += "ˈ"
                stressed = true
            }
            result += phone
            at += rule?.0.count ?? 1
        }
        guard !result.isEmpty else { throw KokoroError.unsupportedText }
        return result
    }

    private func contextual(_ word: String, previous: String?, next: String?) -> String? {
        let beforeVowel = next?.first.map { Self.vowels.contains($0) } == true
        switch word {
        case "a": return "ə"
        case "the": return beforeVowel ? "ði" : "ðə"
        case "to": return beforeVowel ? "tu" : "tə"
        case "of": return "əv"
        case "read": return ["already", "had", "have", "has"].contains(previous ?? "") ? "ɹˈɛd" : "ɹˈid"
        case "lead": return ["pipe", "pipes", "weight", "paint"].contains(next ?? "") ? "lˈɛd" : "lˈid"
        case "wind": return ["up", "down", "around"].contains(next ?? "") ? "wˈInd" : "wˈɪnd"
        default: return nil
        }
    }

    private func plain(_ word: String) -> String {
        word.replacingOccurrences(of: "’", with: "'").lowercased().decomposedStringWithCompatibilityMapping
            .replacingOccurrences(of: #"\p{M}+"#, with: "", options: .regularExpression)
    }

    private func punctuation(_ gap: String) -> String {
        String(gap.compactMap { character in
            switch character {
            case "-", "–", "—": return "—"
            case "。": return "."
            case "！": return "!"
            case "？": return "?"
            default: return ",.!?;:…()\"“”".contains(character) ? character : nil
            }
        })
    }

    private static let ascii = "abcdefghijklmnopqrstuvwxyz"
    private static let vowels = "aeiouy"
    private static let vowelPhones = "ɑæʌɔWIɛɜAɪiOYʊuə"
    private static let titles = ["dr": "doctor", "mr": "mister", "mrs": "missus", "ms": "miz", "prof": "professor", "st": "saint"]
    private static let longVowels: [Character: String] = ["a": "A", "e": "i", "i": "I", "o": "O", "u": "ju"]
    private static let inflections = [("ing", "ɪŋ"), ("ly", "li"), ("ed", ""), ("'s", ""), ("s", "")]
    private static let letters = Dictionary(uniqueKeysWithValues: zip(ascii, [
        "æ", "b", "k", "d", "ɛ", "f", "ɡ", "h", "ɪ", "ʤ", "k", "l", "m", "n", "ɑ", "p",
        "k", "ɹ", "s", "t", "ʌ", "v", "w", "ks", "j", "z",
    ]))
    private static let rules = [
        ("tion", "ʃən"), ("sion", "ʒən"), ("tch", "ʧ"), ("dge", "ʤ"), ("igh", "I"), ("sh", "ʃ"), ("ch", "ʧ"),
        ("th", "θ"), ("ph", "f"), ("ng", "ŋ"), ("ck", "k"), ("qu", "kw"), ("ee", "i"), ("ea", "i"), ("ai", "A"),
        ("ay", "A"), ("oa", "O"), ("oo", "u"), ("ou", "W"), ("ow", "W"), ("oi", "Y"), ("oy", "Y"), ("ar", "ɑɹ"),
        ("or", "ɔɹ"), ("er", "əɹ"), ("ir", "əɹ"), ("ur", "əɹ"),
    ]
    private static let alphabet = Dictionary(uniqueKeysWithValues: zip(ascii, [
        "ˈA", "bˈi", "sˈi", "dˈi", "ˈi", "ˈɛf", "ʤˈi", "ˈAʧ", "ˈI", "ʤˈA", "kˈA", "ˈɛl", "ˈɛm",
        "ˈɛn", "ˈO", "pˈi", "kjˈu", "ˈɑɹ", "ˈɛs", "tˈi", "jˈu", "vˈi", "dˈʌbəlju", "ˈɛks", "wˈI", "zˈi",
    ]))
}
