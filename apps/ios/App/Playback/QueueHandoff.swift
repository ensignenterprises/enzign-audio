import EnzignAPI
import EnzignCore
import SwiftUI

struct QueueHandoff: View {
    @Environment(PlaybackModel.self) private var playback
    @Environment(LibrarySession.self) private var session
    @State private var operation: Task<Void, Never>?
    @State private var busy = false
    @State private var message: String?

    var body: some View {
        Section("Queue handoff") {
            Button { begin(save: true) } label: {
                Label("Save current queue", systemImage: "square.and.arrow.up")
            }
            .disabled(playback.queue == nil || busy)
            Button { begin(save: false) } label: {
                Label("Resume saved queue", systemImage: "play.circle")
            }
            .disabled(busy)
            if busy { ProgressView() }
            if let message { Text(message).font(.footnote).foregroundStyle(Theme.muted) }
        }
        .onDisappear { operation?.cancel() }
    }

    private func begin(save: Bool) {
        operation?.cancel()
        operation = Task { await transfer(save: save) }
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
                let original = playback.queue
                let result = try await source.client.getPlaybackQueue()
                guard !Task.isCancelled, playback.queue == original else { return }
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
            guard !Task.isCancelled else { return }
            message = save ? "Couldn’t save the queue." : "Couldn’t resume the queue."
        }
    }
}
