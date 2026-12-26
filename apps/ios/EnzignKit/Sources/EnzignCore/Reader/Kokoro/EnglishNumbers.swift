import Foundation

let smallNumbers = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen"
    .split(separator: " ").map(String.init)
private let tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(separator: " ").map(String.init)
private let groups = ["thousand", "million", "billion", "trillion", "quadrillion"]
private let irregularOrdinals = [
    "one": "first", "two": "second", "three": "third", "five": "fifth", "eight": "eighth",
    "nine": "ninth", "twelve": "twelfth",
]
private let numerals: [Character: Int] = ["i": 1, "v": 5, "x": 10, "l": 50, "c": 100]

/** Numbers too long to name are read digit by digit. */
func cardinal(_ digits: String) -> [String] {
    guard digits.count <= 15, let number = Int(digits) else {
        return digits.compactMap(\.wholeNumberValue).map { smallNumbers[$0] }
    }
    return cardinal(number)
}

private func cardinal(_ number: Int) -> [String] {
    if number < smallNumbers.count { return [smallNumbers[number]] }
    let base: Int
    let first: [String]
    if number < 100 {
        base = 10
        first = [tens[number / base]]
    } else if number < 1000 {
        base = 100
        first = cardinal(number / base) + ["hundred"]
    } else {
        var place = 1_000
        var group = 0
        while number / place >= 1_000 { place *= 1_000; group += 1 }
        base = place
        first = cardinal(number / base) + [groups[group]]
    }
    return number % base == 0 ? first : first + cardinal(number % base)
}

func ordinal(_ digits: String) -> [String] {
    var words = cardinal(digits)
    let last = words.removeLast()
    words.append(irregularOrdinals[last] ?? (last.hasSuffix("y") ? last.dropLast() + "ieth" : last + "th"))
    return words
}

/** 1984 is "nineteen eighty four" and 1905 "nineteen oh five", but 2005 is "two thousand five". */
func year(_ digits: String) -> [String] {
    let figures = Array(digits)
    let high = String(figures[0...1])
    let low = String(figures[2...3])
    if figures[1] == "0" && figures[2] == "0" { return cardinal(digits) }
    if low == "00" { return cardinal(high) + ["hundred"] }
    if figures[2] == "0" { return cardinal(high) + ["o"] + cardinal(String(figures[3])) }
    return cardinal(high) + cardinal(low)
}

/** "One half", "three quarters", "five eighths". */
func fractionWords(_ high: String, _ low: String) -> [String] {
    let name = low == "2" ? "half" : low == "4" ? "quarter" : ordinal(low).last ?? ""
    return cardinal(high) + [high == "1" ? name : name + "s"]
}

/** The value of a Roman numeral up to eighty-nine, which covers chapters and monarchs. */
func roman(_ word: String) -> Int? {
    let values = word.compactMap { numerals[$0] }
    guard values.count == word.count else { return nil }
    let total = values.indices.reduce(0) { sum, index in
        let next = index + 1 < values.count ? values[index + 1] : 0
        return sum + (values[index] < next ? -values[index] : values[index])
    }
    return (1...89).contains(total) && numeral(total) == word ? total : nil
}

/** The one way to write a number, which "ILL" and "CIVIL" are not. */
private func numeral(_ number: Int) -> String {
    let tens = ["", "x", "xx", "xxx", "xl", "l", "lx", "lxx", "lxxx"]
    let ones = ["", "i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix"]
    return tens[number / 10] + ones[number % 10]
}

/** A number and how far it reaches into the words after it. */
struct NumberReading {
    let phones: String
    let last: Int
    var unit: String?
    /** The mark after it is part of a longer number, like the point of "1,000.50". */
    var joinsNext = false
}

/** Reads the digits in a passage: amounts, years, times, decimals, ranges and fractions. */
struct EnglishNumbers {
    let text: PassageText
    let sounds: EnglishSounds

    func read(_ at: Int, unit: String?) -> NumberReading {
        let word = text.plain[at]
        let digits = String(word.prefix(while: isDigit))
        let suffix = String(word.dropFirst(digits.count))
        if follows(at, ".") && suffix.isEmpty { return decimal(at, digits, unit) }
        if !suffix.isEmpty { return NumberReading(phones: suffixed(digits, suffix), last: at) }
        if follows(at, "-", "–") { return range(at, digits) }
        if follows(at, ":") && digits.count == 2 {
            return NumberReading(phones: sounds.sounds(minutes(digits)), last: at, joinsNext: joinsNext(at))
        }
        return fraction(at, digits) ?? amount(at, digits)
    }

    private func follows(_ at: Int, _ gaps: String...) -> Bool {
        at > 0 && gaps.contains(text.gap(at - 1)) && text.isNumber(at - 1)
    }

    private func suffixed(_ digits: String, _ suffix: String) -> String {
        if ["st", "nd", "rd", "th"].contains(suffix) { return sounds.sounds(ordinal(digits)) }
        if suffix == "s" || suffix == "'s" {
            return sounds.plural(sounds.sounds(digits.count == 4 ? year(digits) : cardinal(digits)))
        }
        return sounds.sounds(cardinal(digits)) + " " + sounds.sound(suffix)
    }

    private func minutes(_ digits: String) -> [String] {
        if digits == "00" { return [] }
        return digits.hasPrefix("0") ? ["o"] + cardinal(String(digits.dropFirst())) : cardinal(digits)
    }

    private func decimal(_ at: Int, _ digits: String, _ unit: String?) -> NumberReading {
        var words = ["point"] + digits.compactMap(\.wholeNumberValue).map { smallNumbers[$0] }
        if let names = currency(wholeStart(at - 1)), digits.count == 2, unit == nil {
            words = digits == "00" ? [] : ["and"] + cardinal(digits) + [digits == "01" ? names[2] : names[3]]
        }
        return NumberReading(phones: sounds.sounds(words), last: at, unit: unit, joinsNext: joinsNext(at))
    }

    private func wholeStart(_ at: Int) -> Int {
        var start = at
        while start > 0 && text.gap(start - 1) == "," && text.isNumber(start - 1) { start -= 1 }
        return start
    }

    private func currency(_ at: Int) -> [String]? { text.before(at).last.flatMap { Self.currencies[$0] } }

    /** "1/2" is a half, while "9/11" and "4/5/1990" are read number by number. */
    private func fraction(_ at: Int, _ digits: String) -> NumberReading? {
        guard text.gap(at) == "/", text.isNumber(at + 1), !text.gap(at + 1).hasPrefix("/"), !follows(at, "/"),
              let low = Int(text.plain[at + 1]), (2...10).contains(low),
              let high = Int(digits), high >= 1, high < low else { return nil }
        return NumberReading(phones: sounds.sounds(fractionWords(digits, String(low))), last: at + 1)
    }

    private func range(_ at: Int, _ first: String) -> NumberReading {
        let (digits, last) = grouped(at, first)
        let phones = "tə " + sounds.sounds(plain(digits, counted: last > at))
        return NumberReading(phones: phones, last: last, joinsNext: joinsNext(last))
    }

    /** The digits of "1,000,000" and its last word. */
    private func grouped(_ at: Int, _ first: String) -> (digits: String, last: Int) {
        var digits = first
        var last = at
        while first.count <= 3 && text.gap(last) == "," && text.isNumber(last + 1) && text.plain[last + 1].count == 3 {
            last += 1
            digits += text.plain[last]
        }
        return (digits, last)
    }

    private func joinsNext(_ last: Int) -> Bool {
        [".", ":", "-", "–", "/"].contains(text.gap(last)) && text.isNumber(last + 1)
    }

    private func amount(_ at: Int, _ first: String) -> NumberReading {
        let (digits, last) = grouped(at, first)
        let names = currency(at)
        let words = plain(digits, counted: last > at || names != nil)
        let unit = names.flatMap { countsLarge(last) ? $0[1] : nil }
        var spoken = words
        if let names, unit == nil { spoken.append(digits == "1" ? names[0] : names[1]) }
        return NumberReading(phones: sounds.sounds(spoken), last: last, unit: unit, joinsNext: joinsNext(last))
    }

    /** "$5 million" and "$2.5 million" name the currency after the large number. */
    private func countsLarge(_ last: Int) -> Bool {
        let after = text.gap(last) == "." && text.isNumber(last + 1) ? last + 1 : last
        return text.gap(after).allSatisfy(\.isWhitespace) && sounds.tables.has("magnitude", text.word(after + 1))
    }

    private func plain(_ digits: String, counted: Bool) -> [String] {
        !counted && digits.count == 4 && (1001...2099).contains(Int(digits) ?? 0) ? year(digits) : cardinal(digits)
    }

    private static let currencies: [Character: [String]] = [
        "$": ["dollar", "dollars", "cent", "cents"],
        "£": ["pound", "pounds", "penny", "pence"],
        "€": ["euro", "euros", "cent", "cents"],
    ]
}
