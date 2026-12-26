import Foundation

private let vowelSounds: Set<Character> = Set("AIOQWYaiuæɑɒɔəɐɛɜɪʊʌᵻᵊ")
private let primary: Character = "ˈ"
private let secondary: Character = "ˌ"
private let sibilants: Set<Character> = Set("szʃʒʧʤ")
private let voiceless: Set<Character> = Set("pkfθsʃʧ")

/** A word with its main stress lowered. */
func half(_ phones: String) -> String {
    String(phones.filter { $0 != secondary }.map { $0 == primary ? secondary : $0 })
}

/** A word that carries the main stress. */
func strong(_ phones: String) -> String {
    if hasMainStress(phones) { return phones }
    if let at = phones.firstIndex(of: secondary) {
        return phones.replacingCharacters(in: at...at, with: String(primary))
    }
    guard let vowel = phones.firstIndex(where: vowelSounds.contains) else { return phones }
    return phones[..<vowel] + String(primary) + phones[vowel...]
}

func hasStress(_ phones: String) -> Bool { phones.contains { $0 == primary || $0 == secondary } }

func hasMainStress(_ phones: String) -> Bool { phones.contains(primary) }

func startsWithVowelSound(_ phones: String) -> Bool {
    phones.first { $0 != primary && $0 != secondary }.map(vowelSounds.contains) == true
}

/** How single words sound, without their neighbours. A regional dictionary makes the accent British. */
public struct EnglishSounds: Sendable {
    let tables: EnglishTables
    private let lexicon: SoundTable
    private let regional: SoundTable?
    private let groups: [String]
    private var british: Bool { regional != nil }

    public init(tables: EnglishTables, lexicon: SoundTable, regional: SoundTable? = nil) {
        self.tables = tables
        self.lexicon = lexicon
        self.regional = regional
        self.groups = tables.keys("spelling").filter { $0.count > 1 }
    }

    func known(_ word: String) -> String? { regional?[word] ?? lexicon[word].map(accent) }

    /** Whether the dictionary has the word, or something it is made from. */
    func isWord(_ word: String) -> Bool { known(word) != nil || ended(word) != nil }

    func sound(_ word: String) -> String {
        if word.isEmpty { return "" }
        if word.contains(where: isDigit) { return mixed(word) }
        if word.count == 1 { return letters(word) }
        return known(word) ?? ended(word) ?? solid(word) ?? spelled(word)
    }

    func sounds(_ words: [String]) -> String { words.map(sound).joined(separator: " ") }

    /** Rewrites American sounds for a British voice. */
    func accent(_ phones: String) -> String { british ? britishSounds(phones) : phones }

    /** "FBI": letter names run together, with the last one strongest. */
    func letters(_ word: String) -> String {
        let names = word.compactMap { tables.value("letter", String($0)).map(accent) }
        return names.dropLast().map(half).joined() + (names.last ?? "")
    }

    func plural(_ phones: String) -> String {
        guard let last = phones.last else { return phones }
        return phones + (sibilants.contains(last) ? weakVowel("z") : "ptkfθT".contains(last) ? "s" : "z")
    }

    private func past(_ phones: String) -> String {
        guard let last = phones.last else { return phones }
        if last == "t" || last == "T" { return flap(phones) + weakVowel("d") }
        if last == "d" { return phones + weakVowel("d") }
        return phones + (voiceless.contains(last) ? "t" : "d")
    }

    private func weakVowel(_ end: String) -> String { (british ? "ɪ" : "ᵻ") + end }

    /** The quick t of "waiting" in American speech. */
    private func flap(_ phones: String) -> String {
        guard !british, phones.last == "t", let before = phones.dropLast().last,
              vowelSounds.contains(before) || before == "ɹ" else { return phones }
        return phones.dropLast() + "T"
    }

    private func ended(_ word: String) -> String? {
        for ending in Self.endings where word.hasSuffix(ending) && word.count - ending.count >= 2 {
            if let phones = stem(String(word.dropLast(ending.count)), ending) { return join(phones, ending) }
        }
        return nil
    }

    private func stem(_ stem: String, _ ending: String) -> String? {
        if ending == "d" { return stem.hasSuffix("e") ? known(stem) : nil }
        if let phones = known(stem) ?? known(stem + "e") { return phones }
        if stem.hasSuffix("i"), let phones = known(stem.dropLast() + "y") { return phones }
        guard ending.hasPrefix("e") || ending.hasPrefix("i"), stem.count > 2, stem.last == stem.dropLast().last else { return nil }
        return known(String(stem.dropLast()))
    }

    private func join(_ phones: String, _ ending: String) -> String {
        switch ending {
        case "'s", "s'", "es", "s": return plural(phones)
        case "ed", "d", "'d": return past(phones)
        case "ing": return flap(phones) + "ɪŋ"
        case "in": return flap(phones) + "ɪn"
        case "er": return flap(phones) + accent("əɹ")
        case "est": return flap(phones) + weakVowel("st")
        default: return phones + (Self.suffixes.first { $0.0 == ending }?.1 ?? "")
        }
    }

    /** "Firelight" from its two known halves, with the stress on the first. */
    private func solid(_ word: String) -> String? {
        guard word.count >= 8 else { return nil }
        for at in stride(from: word.count - 3, through: 3, by: -1) {
            if let left = known(String(word.prefix(at))), let right = known(String(word.dropFirst(at))) {
                return left + half(right)
            }
        }
        return nil
    }

    private func mixed(_ word: String) -> String {
        var runs: [String] = []
        for character in word {
            if let last = runs.last?.last, isDigit(last) == isDigit(character) {
                runs[runs.count - 1].append(character)
            } else {
                runs.append(String(character))
            }
        }
        return runs.map { $0.first.map(isDigit) == true ? sounds(cardinal($0)) : letters($0) }.joined(separator: " ")
    }

    /** Letter-to-sound rules for names that no dictionary has. */
    private func spelled(_ word: String) -> String {
        // A doubled consonant sounds like one.
        let letters = word.filter { ("a"..."z").contains($0) }
            .replacingOccurrences(of: "([b-df-hj-np-tv-z])\\1", with: "$1", options: .regularExpression)
        let vowels: Set<Character> = Set("aeiouy")
        guard letters.contains(where: vowels.contains) else { return self.letters(letters) }
        let characters = Array(letters)
        let silentE = characters.count > 3 && characters.last == "e" && !vowels.contains(characters[characters.count - 2])
        var result = ""
        var at = 0
        while at < characters.count - (silentE ? 1 : 0) {
            let group = groups.first { characters[at...].starts(with: $0) }
            result += group.flatMap { tables.value("spelling", $0) } ?? single(characters, at, silentE)
            at += group?.count ?? 1
        }
        return accent(strong(result))
    }

    private func single(_ word: [Character], _ at: Int, _ silentE: Bool) -> String {
        let soft = at + 1 < word.count && "eiy".contains(word[at + 1])
        if word[at] == "c" && soft { return "s" }
        if word[at] == "g" && soft { return "ʤ" }
        if word[at] == "y" && at > 0 { return "i" }
        if silentE && at == word.count - 3, let long = Self.longVowels[word[at]] { return long }
        return tables.value("spelling", String(word[at])) ?? ""
    }

    private static let longVowels: [Character: String] = ["a": "A", "e": "i", "i": "I", "o": "O", "u": "ju"]
    private static let suffixes = [
        ("ly", "li"), ("ness", "nəs"), ("less", "ləs"), ("ful", "fᵊl"), ("ment", "mənt"),
        ("'ll", "ᵊl"), ("'ve", "əv"), ("'re", "əɹ"),
    ]
    private static let endings = ["'s", "s'", "es", "s", "ed", "'d", "d", "ing", "in", "er", "est"] + suffixes.map(\.0)
}

func isDigit(_ character: Character) -> Bool { ("0"..."9").contains(character) }

private let britishVowels: [Character: String] = ["O": "Q", "æ": "a", "T": "t", "ᵻ": "ɪ", "ɑ": "ɒ", "ɔ": "ɔː"]
private let britishWithR: [Character: String] = ["ə": "ə", "ɜ": "ɜː", "ɔ": "ɔː", "ɑ": "ɑː", "ɛ": "ɛː", "ɪ": "ɪə", "ʊ": "ʊə"]

/** British voices drop the r of "car" and round the vowel of "lot". */
func britishSounds(_ american: String) -> String {
    let phones = Array(american)
    var result = ""
    var at = 0
    while at < phones.count {
        let phone = phones[at]
        let beforeR = at + 1 < phones.count && phones[at + 1] == "ɹ"
        let beyond = at + 2 < phones.count ? phones[at + 2] : " "
        let rolls = beforeR && (vowelSounds.contains(beyond) || beyond == primary || beyond == secondary)
        let stressed = at > 0 && (phones[at - 1] == primary || phones[at - 1] == secondary)
        if beforeR && !rolls, let vowel = britishWithR[phone] {
            result += vowel
            at += 1
        } else if stressed && (phone == "i" || phone == "u") {
            result += "\(phone)ː"
        } else if rolls {
            result += phone == "æ" ? "a" : String(phone)
        } else {
            result += britishVowels[phone] ?? String(phone)
        }
        at += 1
    }
    return result
}
