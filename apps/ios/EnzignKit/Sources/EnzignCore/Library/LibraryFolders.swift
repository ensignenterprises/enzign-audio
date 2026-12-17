import EnzignAPI
import Foundation

public typealias LibrarySong = Components.Schemas.LibrarySong

public struct AudioFolder {
    public let path: [String]

    public init(_ path: [String]) { self.path = path }

    public func contains(_ song: LibrarySong) -> Bool {
        ([song.rootId] + song.folders).starts(with: path)
    }

    public func children(in songs: [LibrarySong]) -> [String] {
        Set(songs.lazy.filter(contains).compactMap { song in
            let location = [song.rootId] + song.folders
            return location.count > path.count ? location[path.count] : nil
        }).sorted { ($0.lowercased(), $0) < ($1.lowercased(), $1) }
    }

    public func music(in songs: [LibrarySong], matching query: String) -> [LibraryTrack] {
        songs.lazy.filter(contains).map(\.track).filter {
            $0.matchesLibraryDetail(query) || $0.codec.localizedCaseInsensitiveContains(query)
        }.sorted { ($0.title.lowercased(), $0.id) < ($1.title.lowercased(), $1.id) }
    }

    /** One ordered array per story, so shuffling can keep its parts together. */
    public func stories(in songs: [LibrarySong]) -> [[LibraryTrack]] {
        let ordered = songs.filter(contains).sorted {
            let a = $0.folders.joined(separator: "/")
            let b = $1.folders.joined(separator: "/")
            let folderA = ($0.rootId, a.lowercased(), a)
            let folderB = ($1.rootId, b.lowercased(), b)
            if folderA != folderB { return folderA < folderB }
            return ($0.folderStoryIndex ?? Int.max, $0.track.collection?.lowercased() ?? "", $0.partIndex ?? Int.max, $0.track.id)
                < ($1.folderStoryIndex ?? Int.max, $1.track.collection?.lowercased() ?? "", $1.partIndex ?? Int.max, $1.track.id)
        }
        var ids: [String] = []
        var grouped: [String: [LibraryTrack]] = [:]
        for song in ordered {
            guard let id = song.track.bookId else { continue }
            if grouped[id] == nil { ids.append(id) }
            grouped[id, default: []].append(song.track)
        }
        return ids.compactMap { grouped[$0] }
    }
}

extension LibraryTrack {
    public func matchesLibraryDetail(_ query: String) -> Bool {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty ||
            [title, artist, collection].compactMap { $0 }.contains { $0.localizedCaseInsensitiveContains(term) } ||
            chapters.contains { $0.title.localizedCaseInsensitiveContains(term) }
    }
}
