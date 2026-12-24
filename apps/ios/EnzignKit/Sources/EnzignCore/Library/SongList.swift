import EnzignAPI
import Foundation
import Observation

/** Every song, or every part of every story, kept while the app is open so that a page doesn't load again. */
@MainActor
@Observable
public final class SongList {
    public private(set) var songs: [Components.Schemas.LibrarySong] = []
    /** Whether [songs] is a whole list, from the server or from the last visit. */
    public private(set) var complete = false
    public private(set) var failed = false

    private static let checkAgain: Duration = .seconds(5 * 60)

    @ObservationIgnored private let connection: DeviceConnection
    @ObservationIgnored private let spoken: Bool
    @ObservationIgnored private var checked: ContinuousClock.Instant?
    @ObservationIgnored private var seenChanges = 0

    public init(connection: DeviceConnection, spoken: Bool) {
        self.connection = connection
        self.spoken = spoken
    }

    /** [changes] counts what this app changed in the library. [now] asks the server in any case. */
    public func refresh(changes: Int, now: Bool = false) async {
        if changes != seenChanges {
            seenChanges = changes
            checked = nil
            complete = false
            songs = []
        }
        if !complete, let client = connection.savedClient, let saved = try? await load(client) {
            guard changes == seenChanges else { return }
            songs = saved
            complete = true
        }
        if !now, let checked, checked.duration(to: ContinuousClock().now) < Self.checkAgain { return }
        failed = false
        do {
            let current = try await load(connection.client)
            guard changes == seenChanges else { return }
            if current != songs { songs = current }
            complete = true
            checked = ContinuousClock().now
        } catch {
            if !Task.isCancelled, changes == seenChanges { failed = !complete }
        }
    }

    /**
     * Asks for large pages, because each one waits for the one before it. An
     * older server ignores that and sends as many songs as [limit].
     */
    private func load(_ client: Client) async throws -> [Components.Schemas.LibrarySong] {
        var all: [Components.Schemas.LibrarySong] = []
        var seen = Set<String>()
        var after: String?
        repeat {
            let page = try await client.listLibraryMusic(query: .init(
                limit: 100, after: after, kind: spoken ? .spoken : .music, bulk: true
            )).ok.body.json
            for song in page.items where spoken == (song.track.bookId != nil) {
                if seen.insert(song.track.id).inserted { all.append(song) }
            }
            if let next = page.nextAfter, next.isEmpty || next == after { throw CocoaError(.coderReadCorrupt) }
            after = page.nextAfter
        } while after != nil
        return all
    }
}
