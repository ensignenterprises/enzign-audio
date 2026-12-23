import EnzignAPI
import EnzignCore
import SwiftUI

/** Moves something between Music and Stories. Asks first, because everyone who uses the server sees the change. */
struct MoveButton: View {
    let title: String
    let target: LibraryKind
    let move: @MainActor () async -> Bool
    @State private var asking = false
    @State private var busy = false
    @State private var failed = false

    private var label: String { target == .spoken ? "Move to Stories" : "Move to Music" }

    var body: some View {
        VStack(spacing: 4) {
            Button(label) { asking = true }
                .buttonStyle(.borderless)
                .tint(Theme.gold)
                .disabled(busy)
            if failed { Text("Couldn’t move it. Check your connection.").font(.caption).foregroundStyle(Theme.error) }
        }
        .confirmationDialog("\(label)?", isPresented: $asking, titleVisibility: .visible) {
            Button("Move") {
                busy = true
                Task {
                    failed = await !move()
                    busy = false
                }
            }
        } message: {
            Text("“\(title)” moves for everyone who uses this server. The file stays where it is, and you can move it back.")
        }
    }
}

/** Moves the song being played to Stories and goes on with it there. */
struct MoveToStories: View {
    @Environment(LibrarySession.self) private var session
    @Environment(PlaybackModel.self) private var playback
    let song: QueueItem

    var body: some View {
        if session.folders.access.isOwner {
            MoveButton(title: song.title, target: .spoken) {
                guard let story = await session.move(.track, song.id, to: .spoken) else { return false }
                // It has moved even if the story can't be opened right now.
                await continueAsStory(story)
                return true
            }
        }
    }

    /** Plays the song's new story from where the song is, unless another song is on by now. */
    private func continueAsStory(_ story: String) async {
        guard let detail = try? await session.client.getLibraryBook(path: .init(bookId: story)).ok.body.json,
              let part = detail.parts.firstIndex(where: { $0.id == song.id }),
              let queue = playback.queue, queue.item.id == song.id
        else { return }
        let position = playback.positionMs
        let playing = playback.isPlaying
        // Resuming the music later should not go back to it.
        if queue.hasNext, let place = playback.currentCue {
            playback.next()
            playback.removeTrack(at: place)
        }
        playback.playBook(detail, at: part, positionMs: position)
        if !playing { playback.pause() }
    }
}
