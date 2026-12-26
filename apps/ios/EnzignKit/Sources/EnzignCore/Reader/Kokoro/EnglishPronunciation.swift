import Foundation

public enum KokoroError: Error {
    case invalidOutput, tooSlow, tooHot, noAudio, invalidModel
}

/** Turns English text into the sounds, stresses and marks that the voices were trained on. */
public struct EnglishPronunciation: Sendable {
    private let sounds: EnglishSounds

    public init(_ sounds: EnglishSounds) { self.sounds = sounds }

    public func words(_ text: String) -> [SpeechWord] {
        var reading = PronunciationReading(text: PassageText(text), sounds: sounds)
        return reading.words().flatMap(parts)
    }

    /** A number with a hundred digits is one word in the book, but too long to say in one go. */
    private func parts(_ word: SpeechWord) -> [SpeechWord] {
        if word.phones.count <= longestWord { return [word] }
        var parts = [""]
        for sound in word.phones.split(separator: " ") {
            var left = Array(sound)
            while !left.isEmpty {
                let piece = left.prefix(longestWord)
                left.removeFirst(piece.count)
                if parts[parts.count - 1].count + piece.count > longestWord { parts.append("") }
                parts[parts.count - 1] += (parts[parts.count - 1].isEmpty ? "" : " ") + String(piece)
            }
        }
        return parts.enumerated().map { index, phones in
            let last = index == parts.count - 1
            return SpeechWord(
                offset: word.offset, phones: phones, lead: index == 0 ? word.lead : "", after: last ? word.after : "",
                rest: last ? word.rest : .none, glued: index == 0 && word.glued, joiner: false
            )
        }
    }
}

private let longestWord = 100

/** What a word turned out to be, besides an ordinary one. */
private struct Spoken {
    let phones: String
    /** Its period belongs to the word and ends nothing. */
    var shortened = false
    /** It has no marks of its own, like either part of "1,000.50". */
    var bare = false
}

private struct PronunciationReading {
    let text: PassageText
    let sounds: EnglishSounds
    private let numbers: EnglishNumbers
    private var result: [SpeechWord] = []
    private var covered = -1
    private var coveredJoins = false
    private var unit: String?
    private var tables: EnglishTables { sounds.tables }

    init(text: PassageText, sounds: EnglishSounds) {
        self.text = text
        self.sounds = sounds
        numbers = EnglishNumbers(text: text, sounds: sounds)
    }

    mutating func words() -> [SpeechWord] {
        guard !text.ranges.isEmpty else { return [] }
        var reader = SpeechMarkReader()
        var opening = reader.read(text.before(0), followsWord: false, precedesWord: true)
        for index in text.ranges.indices {
            let marks = reader.read(text.gap(index), followsWord: true, precedesWord: index + 1 < text.ranges.count)
            add(index, opening, marks)
            opening = marks
        }
        return result
    }

    private mutating func add(_ index: Int, _ opening: SpeechMarks, _ marks: SpeechMarks) {
        let spoken = spoken(index, marks.after)
        let footnote = isFootnote(index)
        var after = spoken.bare ? "" : marks.after
        if spoken.shortened || after == "." && text.startsLower(index + 1) { after.removeFirst(".") }
        if footnote { after.removeFirst(")") }
        let clipped = tables.has("clipped", text.plain[index]) && followsApostrophe(index)
        let phones = spoken.phones + extras(index)
        let follows = result.last?.phones.isEmpty == false && !phones.isEmpty
        let compound = opening.glued && follows && !(text.isNumber(index) && text.isNumber(index - 1))
        result.append(SpeechWord(
            offset: text.ranges[index].location,
            phones: compound ? lean(index, phones) : phones,
            lead: footnote || clipped ? String(opening.lead.dropLast()) : opening.lead,
            after: after,
            rest: rest(index, after, marks.lead),
            glued: compound || follows && runsOn(index),
            joiner: tables.has("joiner", text.plain[index])
        ))
    }

    private func rest(_ index: Int, _ after: String, _ nextLead: String) -> Rest {
        if index + 1 == text.ranges.count { return .sentence }
        if after.contains(where: { ".!?…".contains($0) }) && !text.startsLower(index + 1) { return .sentence }
        return after.contains { ".!?…,;:—)".contains($0) } || nextLead.hasPrefix("(") ? .clause : .none
    }

    private mutating func spoken(_ index: Int, _ after: String) -> Spoken {
        let word = text.plain[index]
        if index <= covered { return Spoken(phones: "", bare: index < covered || coveredJoins) }
        guard let first = word.first, let last = word.last, !isFootnote(index) else { return Spoken(phones: "") }
        if fractionSign(last) != nil { return Spoken(phones: fraction(word)) }
        if isDigit(first) { return number(index) }
        if let phones = numeral(index) { return Spoken(phones: phones) }
        return measure(index) ?? dotted(index) ?? Spoken(phones: plain(index, after))
    }

    private func isFootnote(_ index: Int) -> Bool {
        text.isNumber(index) && text.before(index).hasSuffix("[") && text.gap(index).hasPrefix("]")
    }

    private func followsApostrophe(_ index: Int) -> Bool { text.before(index).last.map { "'’‘".contains($0) } == true }

    private func fraction(_ word: String) -> String {
        guard let (high, low) = word.last.flatMap(fractionSign) else { return "" }
        let part = fractionWords(high, low)
        let whole = String(word.dropLast())
        if whole.isEmpty || !whole.allSatisfy(isDigit) { return sounds.sounds(part) }
        // "Two and a half", but "two and three quarters".
        let spoken = high == "1" ? "ɐ " + sounds.sounds(Array(part.dropFirst())) : sounds.sounds(part)
        return sounds.sounds(cardinal(whole) + ["and"]) + " " + spoken
    }

    private mutating func number(_ index: Int) -> Spoken {
        let reading = numbers.read(index, unit: unit)
        covered = reading.last
        coveredJoins = reading.joinsNext
        unit = reading.unit
        return Spoken(phones: reading.phones, bare: covered > index || coveredJoins)
    }

    /** Words the page writes as signs, and the currency of "$5 million". */
    private mutating func extras(_ index: Int) -> String {
        var words: [String] = []
        if let money = unit, tables.has("magnitude", text.plain[index]) {
            words.append(money)
            unit = nil
        }
        let sign = text.gap(index).first { !$0.isWhitespace }
        if sign == "%" { words.append("percent") }
        if sign == "&" { words.append("and") }
        return words.map { " " + sounds.sound($0) }.joined()
    }

    /** The feet of "6 ft." or "6 ft tall". */
    private func measure(_ index: Int) -> Spoken? {
        guard text.isNumber(index - 1), let name = tables.value("after-number", text.plain[index]) else { return nil }
        return Spoken(phones: sounds.sounds(name.words), shortened: !capitalFollows(index))
    }

    private func capitalFollows(_ index: Int) -> Bool {
        text.startsUpper(index + 1) || index + 1 < text.raw.count && text.raw[index + 1].first.map(isDigit) == true
    }

    private func dotted(_ index: Int) -> Spoken? {
        guard text.gap(index).hasPrefix(".") else { return nil }
        let word = text.plain[index]
        if word == "st" { return street(index) }
        if let title = tables.value("title", word), text.startsUpper(index + 1) {
            return Spoken(phones: sounds.sound(title), shortened: true)
        }
        if let full = tables.value("anywhere", word) { return Spoken(phones: sounds.sound(full), shortened: true) }
        if let full = tables.value("before-number", word), text.isNumber(index + 1) {
            return Spoken(phones: sounds.sound(full), shortened: true)
        }
        if let full = tables.value("short", word) {
            return Spoken(phones: sounds.sound(full), shortened: !capitalFollows(index))
        }
        return isInitial(index) ? initial(index, capitalFollows(index)) : nil
    }

    /** "St. Paul" is a saint and "Baker St." a street. */
    private func street(_ index: Int) -> Spoken {
        let named = text.startsUpper(index - 1) && text.word(index - 1) != "the" && result.last?.rest != .sentence
        return Spoken(phones: sounds.sound(named ? "street" : "saint"), shortened: !named || !text.startsUpper(index + 1))
    }

    private func isInitial(_ index: Int) -> Bool {
        let raw = text.raw[index]
        guard raw.count == 1, raw.first?.isLetter == true else { return false }
        let follows = index > 0 && text.gap(index - 1) == "." && text.raw[index - 1].count == 1
        let leads = text.gap(index) == "." && index + 1 < text.raw.count && text.raw[index + 1].count == 1
        // "Said I." ends a sentence.
        let named = raw == "I" ? startsInitials(index) : raw.first?.isUppercase == true
        return named || follows || leads
    }

    /** The letters of "p.m." are said together. */
    private func runsOn(_ index: Int) -> Bool {
        text.gap(index - 1) == "." && text.raw[(index - 1)...index].allSatisfy { $0.count == 1 && $0.first?.isLetter == true }
    }

    /** "J. R. R. Tolkien", "U.S." and "5 p.m." Only a small one before a capital ends the sentence. */
    private func initial(_ index: Int, _ upperNext: Bool) -> Spoken {
        let name = sounds.sound(text.plain[index])
        let more = text.gap(index) == "."
        let ends = index + 1 == text.ranges.count || upperNext && !more && text.startsLower(index)
        return Spoken(phones: more ? half(name) : name, shortened: !ends)
    }

    /** "Chapter IV", "Henry IV" and "Type II". */
    private func numeral(_ index: Int) -> String? {
        let raw = text.raw[index]
        guard raw.allSatisfy({ "IVXLC".contains($0) }), let value = roman(text.plain[index]).map(String.init) else { return nil }
        let numbered = tables.has("numbered", text.word(index - 1))
        let named = text.startsUpper(index - 1) && tables.has("monarch", text.word(index - 1))
        let counts: Bool
        switch raw {
        case "I": counts = isCountedI(index) || isHeading(index)
        case "V", "X": counts = numbered || named || isHeading(index)
        default: counts = raw.count > 1
        }
        guard counts else { return nil }
        if raw == "IV" && !numbered && (text.startsLower(index - 1) || tables.has("article", text.word(index - 1))) {
            return sounds.letters("iv") // "An IV drip"
        }
        return sounds.sounds(named ? ["the"] + ordinal(value) : cardinal(value))
    }

    /** "V. In the Golden Age", unless the passage starts with a name like "V. S. Naipaul". */
    private func isHeading(_ index: Int) -> Bool {
        index == 0 && (text.ranges.count == 1 || text.gap(0).hasPrefix(".") && !startsInitials(0))
    }

    /** Whether another initial follows, as in "I. M. Pei". */
    private func startsInitials(_ index: Int) -> Bool {
        index + 1 < text.raw.count && text.raw[index + 1].count == 1 && text.startsUpper(index + 1) &&
            text.gap(index + 1).hasPrefix(".")
    }

    /** The one of "Act I, Scene I", but not the reader in "the book I read" or "Book I read". */
    private func isCountedI(_ index: Int) -> Bool {
        guard text.startsUpper(index - 1), let previous = text.word(index - 1) else { return false }
        if previous == "war" && text.word(index - 2) == "world" { return true }
        let follows = !text.startsLower(index + 1) || tables.has("after-numeral", text.word(index + 1))
        return follows && (tables.has("numbered", previous) || tables.has("monarch", previous))
    }

    private func plain(_ index: Int, _ after: String) -> String {
        let word = text.plain[index]
        let ends = index + 1 == text.ranges.count || after.contains { !"“”".contains($0) }
        if isSpelled(index) { return sounds.letters(word) }
        switch word {
        case "a": return after.contains { ",.;:!?”".contains($0) } ? sounds.sound(word) : "ɐ"
        case "i": return half(sounds.sound(word))
        case "the": return vowelFollows(index) ? "ði" : "ðə"
        case "to": return ends ? sounds.accent("tˈu") : vowelFollows(index) ? "tʊ" : "tə"
        case "used" where text.word(index + 1) == "to": return sounds.accent("jˈust")
        case "read" where tables.has("past-after", neighbour(index)): return "ɹˈɛd"
        case "n" where followsApostrophe(index): return "ən"
        default: break
        }
        if word.hasSuffix("in"), let mark = text.gap(index).first, mark == "’" || mark == "'" { return droppedG(word) }
        return homograph(index) ?? ordinary(index, ends)
    }

    private func vowelFollows(_ index: Int) -> Bool {
        guard let next = text.word(index + 1), let first = next.first, let last = next.last else { return false }
        if fractionSign(last) != nil { return startsWithVowelSound(fraction(next)) }
        if isSpelled(index + 1) { return startsWithVowelSound(sounds.letters(next)) }
        if isDigit(first) {
            return startsWithVowelSound(sounds.sound(cardinal(String(next.prefix(while: isDigit)))[0]))
        }
        return startsWithVowelSound(sounds.sound(next))
    }

    /** Capitals that aren't a word are read as letters, unless the whole line shouts. */
    private func isSpelled(_ index: Int) -> Bool {
        let word = text.plain[index]
        let shouting = text.isUpper(index - 1) || text.isUpper(index + 1)
        if !text.isUpper(index) || shouting || word.count > 5 || word.contains(where: isDigit) { return false }
        return word == "us" || !sounds.isWord(word)
    }

    private func droppedG(_ word: String) -> String {
        sounds.known(word + "g").map { $0.dropLast() + "n" } ?? sounds.sound(word)
    }

    /** The word before, unless a mark comes between. */
    private func neighbour(_ index: Int) -> String? { result.last?.rest == Rest.none ? text.word(index - 1) : nil }

    /** "A real live leg". No plain verb can follow "a" and one more word. */
    private func describesOne(_ index: Int) -> Bool {
        let together = result.count > 1 && result.suffix(2).allSatisfy { $0.rest == .none }
        return together && tables.has("single", text.word(index - 2)) && !text.plain[index].hasSuffix("s")
    }

    private func homograph(_ index: Int) -> String? {
        guard let forms = tables.row("homograph", text.plain[index]), forms.count == 3 else { return nil }
        let previous = neighbour(index)
        let asVerb: Bool
        if tables.has("noun-after", previous) {
            asVerb = false
        } else {
            let before = text.plain[index].hasSuffix("s") ? "verb-s-after" : "verb-after"
            if tables.has(before, previous) {
                asVerb = true
            } else if describesOne(index) {
                asVerb = false
            } else if tables.has("pointer", text.word(index + 1)) {
                asVerb = previous == nil || tables.has("joins-clause", previous) // "Close that door"
            } else {
                asVerb = tables.has("verb-before", text.word(index + 1)) || forms[2] == "verb"
            }
        }
        return sounds.accent(asVerb ? forms[1] : forms[0])
    }

    private func ordinary(_ index: Int, _ ends: Bool) -> String {
        let phones = sounds.sound(text.plain[index])
        if ends && tables.has("final", text.plain[index]) { return strong(phones) }
        return text.startsUpper(index) && !phones.isEmpty && !hasStress(phones) ? half(strong(phones)) : phones
    }

    /** Gives the two halves of "well-known" one main stress between them. */
    private mutating func lean(_ index: Int, _ phones: String) -> String {
        guard let before = result.last, hasMainStress(before.phones), hasMainStress(phones) else { return phones }
        let second = tables.has("lean-second", text.plain[index - 1]) ||
            ["ed", "en", "ing"].contains { text.plain[index].hasSuffix($0) }
        if second { result[result.count - 1].phones = half(before.phones) }
        return second ? phones : half(phones)
    }
}

private extension String {
    var words: [String] { split(separator: " ").map(String.init) }

    mutating func removeFirst(_ mark: Character) {
        if let at = firstIndex(of: mark) { remove(at: at) }
    }
}
