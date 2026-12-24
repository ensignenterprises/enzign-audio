import EnzignAPI
import EnzignCore

/**
 * Tells the server which tracks come next while data is saved. A copy can take
 * longer to make than a short song lasts, so it hears of two. It ignores a
 * track that needs no copy, or that has one.
 */
@MainActor
final class SmallerCopies {
    var next: [QueueItem] = []
    private var asked: [String] = []

    /** Call as playback goes on, because someone can leave home in the middle of a song. */
    func ask(_ connection: DeviceConnection?) {
        guard let connection, connection.routes.savesData else {
            asked = []
            return
        }
        let wanted = next.map(\.id)
        guard !wanted.allSatisfy(asked.contains) else { return }
        asked = wanted
        Task {
            // Asking for one again is cheap, and the server may have dropped it for another player.
            for id in wanted { _ = try? await connection.client.prewarmTrack(path: .init(trackId: id)) }
        }
    }
}
