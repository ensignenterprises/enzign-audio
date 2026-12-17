import EnzignAPI
import Foundation

/** Positions in folder playback order, with nil for a story that hasn't been played. */
public func nextStoryIndex(_ positions: [BookPosition?]) -> Int? {
    guard !positions.isEmpty else { return nil }
    let mostRecent = positions.indices.filter { positions[$0]?.finished == false }.max {
        (positions[$0]?.updatedAt ?? .distantPast) < (positions[$1]?.updatedAt ?? .distantPast)
    }
    let afterFinished = positions.lastIndex { $0?.finished == true }.map { $0 + 1 } ?? 0
    return mostRecent ?? positions.indices.dropFirst(afterFinished).first { positions[$0]?.finished != true } ?? 0
}

public func storyCards(_ entries: [ShelfEntry]) -> [ShelfEntry] {
    var seen = Set<String>()
    return entries.compactMap { entry in
        guard let folder = entry.folder else { return entry }
        let key = "\(folder.rootId)/\(folder.path)"
        guard seen.insert(key).inserted else { return nil }
        return ShelfEntry(id: key, title: folder.name, artist: nil, isBook: true, folder: folder, folderCard: true)
    }
}

extension Components.Schemas.LibraryBookDetail {
    public func matchesStoryDetail(_ query: String) -> Bool {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty ||
            [book.title, book.author, book.artist, book.narrator].compactMap { $0 }
                .contains { $0.localizedCaseInsensitiveContains(term) } ||
            parts.contains { $0.matchesLibraryDetail(term) }
    }
}
