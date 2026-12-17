import EnzignCore
import SwiftUI

/** Sleep is local to this device and never follows a saved queue to another player. */
@MainActor @Observable
final class PlayerSleep {
    private(set) var deadline: Date?
    private(set) var atEnd = false
    private(set) var chapterMs: Int64?
    @ObservationIgnored private var task: Task<Void, Never>?

    func cancel() {
        task?.cancel()
        task = nil
        deadline = nil
        atEnd = false
        chapterMs = nil
    }

    func after(minutes: Int, playback: PlaybackModel) {
        cancel()
        let seconds = minutes * 60
        deadline = Date().addingTimeInterval(Double(seconds))
        task = Task { [weak self, weak playback] in
            do { try await Task.sleep(for: .seconds(seconds)) } catch { return }
            guard !Task.isCancelled else { return }
            self?.cancel()
            playback?.pause()
        }
    }

    func end(after chapter: Int64?) {
        cancel()
        atEnd = true
        chapterMs = chapter
    }
}

struct SleepMenu: View {
    @Environment(PlaybackModel.self) private var playback

    var body: some View {
        let sleep = playback.sleep
        let ending = playback.isBook ? "End of chapter" : "End of track"
        Menu {
            ForEach([5, 10, 15, 30, 45, 60], id: \.self) { minutes in
                Button("\(minutes) minutes") { sleep.after(minutes: minutes, playback: playback) }
            }
            Button(ending) { sleep.end(after: playback.queue?.nextChapter(after: playback.positionMs)) }
            Button("Off") { sleep.cancel() }
        } label: {
            HStack {
                Image(systemName: "moon.zzz")
                if let deadline = sleep.deadline {
                    Text(deadline, style: .timer).monospacedDigit().fixedSize()
                } else {
                    Text(sleep.atEnd ? ending : "Sleep timer")
                }
            }
            .foregroundStyle(sleep.atEnd || sleep.deadline != nil ? Theme.gold : Theme.muted)
        }
    }
}

struct RepeatButton: View {
    @Environment(PlaybackModel.self) private var playback

    var body: some View {
        let mode = playback.repeatMode
        Button {
            playback.repeatMode = mode == .off ? .all : mode == .all ? .one : .off
        } label: {
            Image(systemName: mode == .one ? "repeat.1" : "repeat")
                .font(.title2).frame(width: 44, height: 44)
                .foregroundStyle(mode == .off ? Theme.ivory : Theme.gold)
                .accessibilityLabel("Repeat")
                .accessibilityValue(mode.rawValue)
        }
    }
}

struct MusicQueueActions: View {
    @Environment(PlaybackModel.self) private var playback
    let track: LibraryTrack

    var body: some View {
        if !playback.isBook {
            Button { playback.enqueue(track, next: true) } label: { Label("Play Next", systemImage: "text.insert") }
            Button { playback.enqueue(track, next: false) } label: { Label("Add to Queue", systemImage: "text.append") }
        }
    }
}
