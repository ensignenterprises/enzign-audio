import EnzignAPI
import EnzignCore
import SwiftUI

struct QueueHandoff: View {
    @Environment(PlaybackModel.self) private var playback
    @Environment(LibrarySession.self) private var session
    @State private var busy = false
    @State private var message: String?

    var body: some View {
        Section("Queue handoff") {
            Button { Task { await transfer(save: true) } } label: {
                Label("Save current queue", systemImage: "square.and.arrow.up")
            }
            .disabled(playback.queue == nil || busy)
            Button { Task { await transfer(save: false) } } label: {
                Label("Resume saved queue", systemImage: "play.circle")
            }
            .disabled(busy)
            if busy { ProgressView() }
            if let message { Text(message).font(.footnote).foregroundStyle(Theme.muted) }
        }
    }

    private func transfer(save: Bool) async {
        guard !busy else { return }
        let source = session.connection
        busy = true
        message = nil
        defer { busy = false }
        do {
            if save {
                guard let snapshot = playback.snapshot(for: source) else {
                    message = "Choose a queue of up to 500 tracks."
                    return
                }
                _ = try await source.client.savePlaybackQueue(body: .json(snapshot)).noContent
                message = "Queue saved for this profile."
            } else {
                let result = try await source.client.getPlaybackQueue()
                if case .notFound = result {
                    message = "No saved queue available."
                    return
                }
                let saved = try result.ok.body.json
                try Task.checkCancellation()
                guard playback.restore(saved, from: source) else {
                    message = "This queue is no longer available."
                    return
                }
                playback.showPlayer = true
            }
        } catch {
            message = save ? "Couldn’t save the queue." : "Couldn’t resume the queue."
        }
    }
}
