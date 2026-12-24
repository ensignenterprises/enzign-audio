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
    /** How many taps on each favorite are still being saved. */
    @ObservationIgnored private var saving: [String: Int] = [:]
    @ObservationIgnored private var saves = 0
    @ObservationIgnored private var turn: Task<Bool, Never>?
    private let client: Client

    init(client: Client) {
        self.client = client
    }

    func refresh() async {
        let before = saves
        do {
            let list = try await client.listFavorites().ok.body.json.items
            failed = false
            // A list asked for before a save finished can't know of it, so it is left out.
            guard before == saves else { return }
            items = list
            let tapped = keys.intersection(saving.keys)
            keys = Set(list.map { Self.key($0.kind, $0.id) }).subtracting(saving.keys).union(tapped)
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
        saving[key, default: 0] += 1
        // In turn, so that the last of two quick taps also reaches the server last.
        let previous = turn, client = client
        let save = Task { () -> Bool in
            _ = await previous?.value
            do {
                if adding {
                    _ = try await client.addFavorite(path: .init(kind: kind, itemId: id))
                } else {
                    _ = try await client.removeFavorite(path: .init(kind: kind, itemId: id))
                }
                return true
            } catch {
                return false
            }
        }
        turn = save
        let saved = await save.value
        let left = (saving[key] ?? 1) - 1
        saving[key] = left == 0 ? nil : left
        if saved {
            saves += 1
            await refresh()
        } else if left == 0 {
            if items.contains(where: { Self.key($0.kind, $0.id) == key }) { keys.insert(key) } else { keys.remove(key) }
        }
    }

    private static func key(_ kind: FavoriteKind, _ id: String) -> String {
        kind.rawValue + "/" + id
    }
}
