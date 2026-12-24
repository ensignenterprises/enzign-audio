import EnzignAPI
import Foundation

public typealias LibraryAlbum = Components.Schemas.LibraryAlbum
public typealias LibraryBook = Components.Schemas.LibraryBook
public typealias LibraryStoryFolder = Components.Schemas.LibraryStoryFolder
public typealias FavoriteKind = Components.Schemas.FavoriteKind

/** An album or book as shelves, recents and favorites show it. In recents it can also be a song. */
public struct ShelfEntry: Hashable, Codable, Sendable, Identifiable {
    public let itemId: String
    public let title: String
    public let artist: String?
    public let isBook: Bool
    public let count: Int
    public let narrator: String?
    public let series: String?
    public let seriesIndex: Double?
    public let folder: LibraryStoryFolder?
    public let folderCard: Bool
    /** Set for a song, which opens its album. */
    public private(set) var song: Song?

    public struct Song: Hashable, Codable, Sendable {
        let albumId: String?
        let album: String
    }

    public init(song id: String, title: String, artist: String?, albumId: String?, album: String) {
        self.init(id: id, title: title, artist: artist, isBook: false)
        song = Song(albumId: albumId, album: album)
    }

    /** The song, or the story that a spoken track is part of. */
    init(played track: LibraryTrack) {
        if let book = track.bookId {
            self.init(id: book, title: track.collection ?? track.title, artist: track.artist, isBook: true)
        } else {
            self.init(song: track.id, title: track.title, artist: track.artist, albumId: track.albumId, album: track.collection ?? track.title)
        }
    }

    /** What opens for this entry: a song has no page of its own. */
    public var page: ShelfEntry {
        guard let song, let album = song.albumId else { return self }
        return ShelfEntry(id: album, title: song.album, artist: artist, isBook: false)
    }

    public init(
        id: String, title: String, artist: String?, isBook: Bool, count: Int = 0,
        narrator: String? = nil, series: String? = nil, seriesIndex: Double? = nil,
        folder: LibraryStoryFolder? = nil, folderCard: Bool = false
    ) {
        itemId = id
        self.title = title
        self.artist = artist
        self.isBook = isBook
        self.count = count
        self.narrator = narrator
        self.series = series
        self.seriesIndex = seriesIndex
        self.folder = folder
        self.folderCard = folderCard
    }

    public init(_ album: LibraryAlbum) {
        self.init(id: album.id, title: album.title, artist: album.artist, isBook: false, count: Int(album.trackCount))
    }

    public init(_ book: LibraryBook) {
        self.init(book: book, artist: book.author ?? book.artist)
    }

    public static func continueListening(_ book: LibraryBook) -> Self {
        let artist = book.author ?? book.artist
        guard let name = book.folder?.name else { return Self(book: book, artist: artist) }
        let byline = [name, artist == name ? nil : artist].compactMap { $0 }.joined(separator: " · ")
        return Self(book: book, artist: byline)
    }

    private init(book: LibraryBook, artist: String?) {
        self.init(
            id: book.id, title: book.title, artist: artist, isBook: true, count: Int(book.partCount),
            narrator: book.narrator, series: book.series, seriesIndex: book.seriesIndex, folder: book.folder
        )
    }

    /** Unique across albums and books. */
    public var id: String { (folderCard ? "story-folder/" : isBook ? "book/" : song == nil ? "album/" : "track/") + itemId }
    public var kind: FavoriteKind { isBook ? .book : song == nil ? .album : .track }
}

extension Components.Schemas.Recent {
    public var entry: ShelfEntry? {
        album.map { ShelfEntry($0) } ?? book.map { ShelfEntry($0) } ?? track.map { ShelfEntry(played: $0) }
    }
}

extension Components.Schemas.Favorite {
    public var entry: ShelfEntry? { album.map(ShelfEntry.init) ?? book.map(ShelfEntry.init) }
}

/** A page of results and the offset of the next page, if any. */
public struct Page<Item: Sendable>: Sendable {
    public let items: [Item]
    public let next: Int?

    public init(items: [Item], next: Int?) {
        self.items = items
        self.next = next
    }
}

extension Page: Equatable where Item: Equatable {}

/** Item IDs with the item at [from] moved to [to], for a playlist reorder request. */
public func moved(_ ids: [String], from: Int, to: Int) -> [String] {
    guard ids.indices.contains(from), ids.indices.contains(to), from != to else { return ids }
    var result = ids
    result.insert(result.remove(at: from), at: to)
    return result
}

/** Formats milliseconds as m:ss or h:mm:ss. */
public func elapsedTime(_ milliseconds: Int64) -> String {
    let seconds = max(0, milliseconds / 1000)
    let hours = seconds / 3600
    let minutes = seconds / 60 % 60
    let rest = seconds % 60
    let pad = { (value: Int64) in value < 10 ? "0\(value)" : "\(value)" }
    return hours > 0 ? "\(hours):\(pad(minutes)):\(pad(rest))" : "\(minutes):\(pad(rest))"
}
