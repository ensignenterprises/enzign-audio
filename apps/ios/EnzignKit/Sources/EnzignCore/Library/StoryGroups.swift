import Foundation

public enum StoryCredit: String, CaseIterable, Hashable, Sendable {
    case authors = "Authors"
    case narrators = "Narrators"
    case series = "Series"

    public func groups(_ books: [ShelfEntry]) -> [StoryGroup] {
        var labels: [String: String] = [:]
        var grouped: [String: [ShelfEntry]] = [:]
        for book in books {
            let credit: String? = switch self {
            case .authors: book.artist
            case .narrators: book.narrator
            case .series: book.series
            }
            guard let credit = credit?.trimmingCharacters(in: .whitespacesAndNewlines), !credit.isEmpty else { continue }
            let author = book.artist?.trimmingCharacters(in: .whitespacesAndNewlines)
            let label = self == .series && author?.isEmpty == false ? "\(credit) · \(author ?? "")" : credit
            let key = label.lowercased()
            if labels[key] == nil { labels[key] = label }
            grouped[key, default: []].append(book)
        }
        return grouped.keys.sorted().map { key in
            let entries = (grouped[key] ?? []).sorted {
                ($0.series?.lowercased() ?? "", $0.seriesIndex ?? .infinity) <
                    ($1.series?.lowercased() ?? "", $1.seriesIndex ?? .infinity)
            }
            return StoryGroup(id: key, label: labels[key] ?? key, entries: entries)
        }
    }
}

public struct StoryGroup: Identifiable, Sendable {
    public let id: String
    public let label: String
    public let entries: [ShelfEntry]
}

/** Resume the most recent unfinished volume and run forward. A completed series replays from the start. */
public func seriesPlaybackOrder(_ ids: [String], positions: [String: BookPosition]) -> [String] {
    var seen = Set<String>()
    let unique = ids.filter { seen.insert($0).inserted }
    let unfinished = unique.filter { positions[$0]?.finished != true }
    guard let start = nextStoryIndex(unfinished.map { positions[$0] }) else { return unique }
    return Array(unfinished.dropFirst(start))
}
