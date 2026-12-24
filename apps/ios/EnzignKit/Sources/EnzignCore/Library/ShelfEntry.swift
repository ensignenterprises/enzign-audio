import EnzignAPI
import Foundation

public typealias LibraryAlbum = Components.Schemas.LibraryAlbum
public typealias LibraryBook = Components.Schemas.LibraryBook
public typealias LibraryStoryFolder = Components.Schemas.LibraryStoryFolder
public typealias FavoriteKind = Components.Schemas.FavoriteKind

/** An album or book as shelves, recents and favorites show it. */
public struct ShelfEntry: Hashable, Sendable, Identifiable {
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
    public var id: String { (folderCard ? "story-folder/" : isBook ? "book/" : "album/") + itemId }
    public var kind: FavoriteKind { isBook ? .book : .album }
}

extension Components.Schemas.Recent {
    public var entry: ShelfEntry? { album.map(ShelfEntry.init) ?? book.map(ShelfEntry.init) }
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
