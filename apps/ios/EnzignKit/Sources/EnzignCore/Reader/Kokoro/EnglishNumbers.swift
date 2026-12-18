let smallNumbers = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen"
    .split(separator: " ").map(String.init)
private let tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(separator: " ").map(String.init)
private let groups = ["thousand", "million", "billion", "trillion", "quadrillion"]
let ordinalSuffixes: Set<String> = ["st", "nd", "rd", "th"]
private let irregularOrdinals = [
    "one": "first", "two": "second", "three": "third", "five": "fifth", "eight": "eighth",
    "nine": "ninth", "twelve": "twelfth",
]

func cardinal(_ digits: String) -> [String] {
    guard digits.count <= 18, let number = Int(digits) else {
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
