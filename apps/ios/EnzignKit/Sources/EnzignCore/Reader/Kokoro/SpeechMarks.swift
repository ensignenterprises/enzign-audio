import Foundation

/** The marks between two words, split into those that close the first and those that open the second. */
struct SpeechMarks {
    var after = ""
    var lead = ""
    /** The words are one: "well-known". */
    var glued = false
}

/** Remembers which quotation marks are open, because a straight one looks the same at both ends. */
struct SpeechMarkReader {
    private var straightOpen = false
    private var singleOpen = false

    mutating func read(_ gap: String, followsWord: Bool, precedesWord: Bool) -> SpeechMarks {
        var marks = SpeechMarks()
        if followsWord && precedesWord && Self.hyphens.contains(gap) {
            marks.glued = true
            return marks
        }
        let characters = gap.flatMap { $0 == "\r\n" ? [" "] : [$0] }
        var spaced = !followsWord
        var at = 0
        while at < characters.count {
            let mark = characters[at]
            let next = at + 1 < characters.count ? characters[at + 1] : nil
            let touchesNext = next.map { !$0.isWhitespace && !",.;:!?—–-".contains($0) } ?? precedesWord
            if mark.isWhitespace {
                spaced = true
            } else if opens(mark, spaced && touchesNext) {
                marks.lead.append("([".contains(mark) ? "(" : "“")
                if mark == "\"" { straightOpen = true }
                if "‘'".contains(mark) { singleOpen = true }
            } else if closes(mark, marks, precedesWord) {
                marks.after.append(")]".contains(mark) ? ")" : "”")
                if mark == "\"" { straightOpen = false }
                if "’'".contains(mark) { singleOpen = false }
            } else if mark == "." {
                at = dots(characters, at, &marks)
            } else if let stop = Self.stops[mark] {
                add(stop, to: &marks)
            } else if "—–―".contains(mark) || mark == "-" && (spaced || next == "-" || next?.isWhitespace == true) {
                add("—", to: &marks)
                spaced = true
            }
            at += 1
        }
        return marks
    }

    private func opens(_ mark: Character, _ fits: Bool) -> Bool {
        switch mark {
        case "“", "«", "„", "(", "[": return true
        case "\"": return !straightOpen && fits
        case "‘", "'": return fits
        default: return false
        }
    }

    private func closes(_ mark: Character, _ marks: SpeechMarks, _ precedesWord: Bool) -> Bool {
        switch mark {
        case "”", "»", "\"", ")", "]": return true
        case "’", "'": return singleOpen && (!marks.after.isEmpty || !precedesWord)
        default: return false
        }
    }

    /** Three dots, with or without spaces between them, are one ellipsis. */
    private func dots(_ gap: [Character], _ from: Int, _ marks: inout SpeechMarks) -> Int {
        var last = from
        var next = from + 1
        while next < gap.count && (gap[next] == "." || gap[next] == " " && next + 1 < gap.count && gap[next + 1] == ".") {
            if gap[next] == "." { last = next }
            next += 1
        }
        add(last > from ? "…" : ".", to: &marks)
        return last
    }

    private func add(_ mark: Character, to marks: inout SpeechMarks) {
        if marks.after.last != mark && !(mark == "." && marks.after.last == "…") { marks.after.append(mark) }
    }

    private static let hyphens: Set<String> = ["-", "\u{2010}", "\u{2011}", "\u{AD}"]
    private static let stops: [Character: Character] = [
        ",": ",", ";": ";", ":": ":", "!": "!", "?": "?", "…": "…", "。": ".", "！": "!", "？": "?",
    ]
}
