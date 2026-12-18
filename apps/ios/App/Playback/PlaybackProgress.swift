import EnzignAPI
import EnzignCore
import Foundation
import Observation

@MainActor @Observable
final class PlaybackProgress {
    private var revision = 0
    @ObservationIgnored private var positions: PositionLog?
    @ObservationIgnored private var connection: DeviceConnection?
    @ObservationIgnored private var flushTask: Task<Void, Never>?
    @ObservationIgnored private var flushAgain = false
    @ObservationIgnored private var lastSaved = Date.distantPast

    func attach(_ connection: DeviceConnection?, positions: PositionLog?) {
        flushTask?.cancel()
        flushTask = nil
        flushAgain = false
        self.connection = connection
        self.positions = positions
        revision &+= 1
        flush()
    }

    func position(book: String) -> BookPosition? { positions?.position(book: book) }

    func positions(books: [String]) -> [String: BookPosition] {
        _ = revision
        return positions?.positions(books: books) ?? [:]
    }

    func save(_ position: BookPosition, force: Bool) {
        guard let positions, force || position.updatedAt.timeIntervalSince(lastSaved) >= 5 else { return }
        lastSaved = position.updatedAt
        positions.save(position)
        revision &+= 1
        flush()
    }

    func flush() {
        guard let positions, let client = connection?.client else { return }
        guard flushTask == nil else {
            flushAgain = true
            return
        }
        flushTask = Task { [weak self] in
            await positions.flush { position in
                _ = try await client.saveProgress(
                    path: .init(kind: .book, itemId: position.bookId), body: .json(position.update)
                )
            }
            guard !Task.isCancelled, let self else { return }
            self.flushTask = nil
            if self.flushAgain {
                self.flushAgain = false
                self.flush()
            }
        }
    }
}
