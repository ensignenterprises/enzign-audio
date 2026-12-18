import SwiftUI

/// Only unpaired reading uses an inset outside navigation. Paired playback
/// lives inside the tab view so the tab bar always owns the bottom edge.
enum PlaybackBarPlacement: Equatable {
    case standalone, accessory, insideTab

    static func resolve(paired: Bool, supportsAccessory: Bool) -> Self {
        if !paired { return .standalone }
        return supportsAccessory ? .accessory : .insideTab
    }

    static func current(paired: Bool) -> Self {
        if #available(iOS 26.1, *) { return resolve(paired: paired, supportsAccessory: true) }
        return resolve(paired: paired, supportsAccessory: false)
    }
}

enum PlaybackBarSource: Equatable {
    case reader, library

    static func resolve(readerVisible: Bool, hasReader: Bool, readerOwnsControls: Bool, hasQueue: Bool) -> Self? {
        guard !readerVisible else { return nil }
        if hasReader && (readerOwnsControls || !hasQueue) { return .reader }
        return hasQueue ? .library : nil
    }
}

extension AppModel {
    var barSource: PlaybackBarSource? {
        PlaybackBarSource.resolve(
            readerVisible: readerPageVisible, hasReader: narrator.session?.document != nil,
            readerOwnsControls: narrator.controlsSession != nil, hasQueue: playback.queue != nil
        )
    }
}

struct PlaybackBar: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        HStack(spacing: 0) {
            switch app.barSource {
            case .reader:
                if let book = app.narrator.session?.document?.book {
                    Button { app.showReadingPlayer = true } label: {
                        Label(book.title, systemImage: "book")
                            .lineLimit(1)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .padding(.leading, 16)
                    if app.playback.queue != nil {
                        action("Resume audio queue", image: app.playback.isBook ? "headphones" : "music.note") {
                            app.playback.resume()
                        }
                    }
                    action(app.narrator.isPlaying ? "Pause reading" : "Resume reading",
                           image: app.narrator.isPlaying ? "pause.fill" : "play.fill") {
                        app.narrator.toggle()
                    }
                }
            case .library:
                NowPlayingBar()
                if app.narrator.session != nil {
                    action("Resume reading", image: "book.fill") { app.narrator.play() }
                }
            case nil: EmptyView()
            }
        }

    }

    private func action(_ title: String, image: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Image(systemName: image).frame(width: 44, height: 44).accessibilityLabel(title)
        }
    }
}
