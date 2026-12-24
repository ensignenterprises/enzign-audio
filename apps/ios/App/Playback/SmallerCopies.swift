import EnzignAPI
import EnzignCore

/**
 * Tells the server which tracks come next while data is saved. A copy can take
 * longer to make than a short song lasts, so it hears of two. It ignores a
 * track that needs no copy, or that has one.
 */
@MainActor
final class SmallerCopies {
    private var asked: [String] = []

    func prepare(_ next: [QueueItem], on connection: DeviceConnection?) {
        guard let connection, connection.routes.savesData else { return }
        let new = next.map(\.id).filter { !asked.contains($0) }
        asked = next.map(\.id)
        guard !new.isEmpty else { return }
        Task {
            // In order, because the server makes the last one after the one it is making.
            for id in new { _ = try? await connection.client.prewarmTrack(path: .init(trackId: id)) }
        }
    }
}
