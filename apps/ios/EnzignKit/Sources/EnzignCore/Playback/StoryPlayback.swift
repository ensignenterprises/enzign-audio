import EnzignAPI

struct StoryResume: Codable, Equatable, Sendable {
    let partOffset: Int
    let positionMs: Int64
}

extension PlaybackQueue {
    public static func storyFolder(
        _ stories: [Components.Schemas.LibraryBookDetail], start: Int, positions: [String: BookPosition]
    ) -> (queue: PlaybackQueue, positionMs: Int64, rate: Float?) {
        let items = stories.flatMap { story in
            let book = story.book
            let saved = positions[book.id].flatMap { $0.finished ? nil : $0 }
            let resumePart = story.parts.firstIndex { $0.id == saved?.partId }
            return story.parts.enumerated().map { index, track in
                var item = QueueItem(track: track, artist: book.author ?? book.artist, collection: book.title, bookId: book.id)
                if let saved, let resumePart {
                    let duration = Int64(story.parts[resumePart].durationMs)
                    let position = duration > 0 ? min(saved.positionMs, duration) : saved.positionMs
                    item.storyResume = StoryResume(partOffset: resumePart - index, positionMs: position)
                }
                return item
            }
        }
        let first = stories.prefix(start).reduce(0) { $0 + $1.parts.count }
        var queue = PlaybackQueue(items: items, start: first)
        let rate = queue.item.storyResume.flatMap { _ in positions[stories[start].book.id] }
            .map { Float(min(max($0.rate, 0.25), 4)) }
        let position = queue.resumeStory(enteringFrom: nil)
        return (queue, position, rate)
    }

    /** Called after a default queue move, before loading the destination file. */
    public mutating func resumeStory(enteringFrom book: String?) -> Int64 {
        guard item.bookId != book, let resume = item.storyResume else { return 0 }
        jump(to: current + resume.partOffset)
        return resume.positionMs
    }
}
