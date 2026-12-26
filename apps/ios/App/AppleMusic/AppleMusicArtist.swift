import Foundation

/** An artist in a playlist or album, with the places of their songs in it. */
struct AppleMusicArtist: Hashable, Identifiable {
    let name: String
    let positions: [Int]

    var id: String { name }

    /**
     * The artists behind [credits], one credit per song, by name. "Ana & Ben" is an artist of
     * its own, as a duo would be, and its songs also count for Ana when Ana is credited alone
     * on another song.
     */
    static func list(credits: [String]) -> [AppleMusicArtist] {
        var names: [String: String] = [:]
        for credit in credits.map(trimmed) where !credit.isEmpty && names[credit.lowercased()] == nil {
            names[credit.lowercased()] = credit
        }
        var positions: [String: [Int]] = [:]
        for (position, credit) in credits.enumerated() {
            let whole = trimmed(credit)
            for key in Set((parts(of: whole) + [whole]).map { $0.lowercased() }) where names[key] != nil {
                positions[key, default: []].append(position)
            }
        }
        return names
            .map { AppleMusicArtist(name: $0.value, positions: positions[$0.key] ?? []) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private static func parts(of credit: String) -> [String] {
        [", ", " & ", " feat. "].reduce([credit]) { parts, separator in
            parts.flatMap { $0.components(separatedBy: separator) }
        }.map(trimmed)
    }

    private static func trimmed(_ name: String) -> String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
