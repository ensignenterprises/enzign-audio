import EnzignAPI
import EnzignCore
import SwiftUI

struct SeriesPlayButton: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let entries: [ShelfEntry]
    @State private var requested = false
    @State private var failed = false

    var body: some View {
        Button { requested = true } label: {
            if requested {
                ProgressView("Preparing series…")
            } else {
                Label(failed ? "Couldn’t load series. Try again" : "Play series", systemImage: "play.fill")
            }
        }
        .buttonStyle(.borderedProminent)
        .disabled(requested)
        .task(id: requested) {
            guard requested else { return }
            defer { requested = false }
            do {
                try await play()
                failed = false
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }

    private func play() async throws {
        let ids = entries.map(\.itemId)
        let remote = try await session.storyProgress(ids)
        let local = playback.savedPositions(books: ids)
        var positions: [String: BookPosition] = [:]
        for id in ids { positions[id] = latestPosition(local: local[id], server: remote[id]) }
        let order = seriesPlaybackOrder(ids, positions: positions)
        let client = session.client
        var stories: [LibraryBookDetail] = []
        // Bound parallel downloads and preserve series order even if the last book arrives first.
        for start in stride(from: 0, to: order.count, by: 4) {
            try Task.checkCancellation()
            let batch = order[start..<min(start + 4, order.count)]
            let details = try await withThrowingTaskGroup(of: LibraryBookDetail.self) { group in
                for id in batch {
                    group.addTask { try await client.getLibraryBook(path: .init(bookId: id)).ok.body.json }
                }
                var loaded: [String: LibraryBookDetail] = [:]
                for try await story in group { loaded[story.book.id] = story }
                return loaded
            }
            for id in batch {
                guard let detail = details[id], !detail.parts.isEmpty else { throw URLError(.badServerResponse) }
                stories.append(detail)
            }
        }
        try Task.checkCancellation()
        guard let first = stories.first else { return }
        playback.playStoryFolder(stories, at: 0, positions: positions)
        session.listened(ShelfEntry(first.book))
    }
}
