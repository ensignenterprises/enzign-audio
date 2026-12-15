import EnzignAPI
import EnzignCore
import Foundation
import Observation

typealias Favorite = Components.Schemas.Favorite

/** The profile's favorite tracks, albums and books, kept on the server. */
@MainActor
@Observable
final class FavoritesModel {
    private(set) var items: [Favorite] = []
    private(set) var failed = false
    private var keys: Set<String> = []
    private let client: Client

    init(client: Client) {
        self.client = client
    }

    func refresh() async {
        do {
            items = try await client.listFavorites().ok.body.json.items
            keys = Set(items.map { Self.key($0.kind, $0.id) })
            failed = false
        } catch {
            failed = true
        }
    }

    func contains(_ kind: FavoriteKind, _ id: String) -> Bool {
        keys.contains(Self.key(kind, id))
    }

    /** Adds or removes a favorite at once, and puts it back if the server refuses. */
    func toggle(_ kind: FavoriteKind, _ id: String) async {
        let key = Self.key(kind, id)
        let adding = !keys.contains(key)
        if adding { keys.insert(key) } else { keys.remove(key) }
        do {
            if adding {
                _ = try await client.addFavorite(path: .init(kind: kind, itemId: id))
            } else {
                _ = try await client.removeFavorite(path: .init(kind: kind, itemId: id))
            }
            await refresh()
        } catch {
            if adding { keys.remove(key) } else { keys.insert(key) }
        }
    }

    private static func key(_ kind: FavoriteKind, _ id: String) -> String {
        kind.rawValue + "/" + id
    }
}
