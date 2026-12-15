import EnzignAPI
import EnzignCore
import Foundation
import Observation

typealias Playlist = Components.Schemas.Playlist
typealias PlaylistDetail = Components.Schemas.PlaylistDetail

/** The profile's playlists, kept on the server. */
@MainActor
@Observable
final class PlaylistsModel {
    private(set) var items: [Playlist] = []
    private(set) var loaded = false
    private(set) var failed = false
    private let client: Client

    init(client: Client) {
        self.client = client
    }

    func refresh() async {
        do {
            items = try await client.listPlaylists().ok.body.json.items
            failed = false
        } catch {
            failed = true
        }
        loaded = true
    }

    @discardableResult
    func create(_ name: String, tracks: [String] = []) async -> Bool {
        let request = Components.Schemas.PlaylistCreate(name: name, trackIds: tracks.isEmpty ? nil : tracks)
        let created = (try? await client.createPlaylist(body: .json(request))) != nil
        await refresh()
        return created
    }

    func rename(_ playlist: Playlist, to name: String) async -> Bool {
        let renamed = (try? await client.renamePlaylist(path: .init(playlistId: playlist.id), body: .json(.init(name: name)))) != nil
        await refresh()
        return renamed
    }

    func delete(_ playlist: Playlist) async {
        _ = try? await client.deletePlaylist(path: .init(playlistId: playlist.id))
        await refresh()
    }

    func detail(_ id: String) async throws -> PlaylistDetail {
        try await client.getPlaylist(path: .init(playlistId: id)).ok.body.json
    }

    func add(_ trackIds: [String], to playlist: Playlist) async -> Bool {
        let added = (try? await client.addPlaylistItems(path: .init(playlistId: playlist.id), body: .json(.init(trackIds: trackIds)))) != nil
        await refresh()
        return added
    }

    func remove(item: String, from playlistId: String) async -> Bool {
        (try? await client.removePlaylistItem(path: .init(playlistId: playlistId, itemId: item))) != nil
    }

    func reorder(_ playlistId: String, itemIds: [String]) async -> Bool {
        (try? await client.reorderPlaylist(path: .init(playlistId: playlistId), body: .json(.init(itemIds: itemIds)))) != nil
    }
}
