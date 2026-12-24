import EnzignCore
import SwiftUI

/** The mini player above the tab bar; tapping it opens the full player. */
struct NowPlayingBar: View {
    @Environment(PlaybackModel.self) private var playback

    var body: some View {
        if let item = playback.queue?.item {
            VStack(spacing: 0) {
                ProgressView(value: Double(playback.positionMs), total: Double(max(playback.durationMs, 1)))
                    .tint(Theme.gold)
                    .scaleEffect(x: 1, y: 0.6)
                HStack(spacing: 12) {
                    CoverArt(title: item.collection ?? item.title, book: playback.isBook, item: item.cover, edge: 40)
                        .frame(width: 40, height: 40)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.title).font(.subheadline).foregroundStyle(Theme.ivory).lineLimit(1)
                        Text(status(item))
                            .font(.caption).foregroundStyle(playback.failed ? Theme.error : Theme.muted).lineLimit(1)
                    }
                    Spacer()
                    if playback.buffering { ProgressView().tint(Theme.muted) }
                    Button { playback.togglePlay() } label: {
                        Image(systemName: playback.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title2)
                            .frame(width: 44, height: 44)
                            .accessibilityLabel(playback.isPlaying ? "Pause" : "Play")
                    }
                    .foregroundStyle(Theme.ivory)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 2)
            }
            .contentShape(Rectangle())
            .onTapGesture { playback.showPlayer = true }
        }
    }

    private func status(_ item: QueueItem) -> String {
        if playback.failed { return "Couldn’t play this track" }
        if playback.voice?.preparing != nil { return VoiceCleanupControl.preparing }
        return item.artist ?? item.collection ?? ""
    }
}

/** The full player: seek, controls, speed for books and the queue or chapters. */
struct FullPlayerView: View {
    @Environment(PlaybackModel.self) private var playback
    @Environment(\.dismiss) private var dismiss
    @State private var scrubbing: Double?
    @State private var showQueue = false
    @State private var driving = false
    @State private var bookmarksBook: BookmarkBook?
    let open: (LibraryRoute) -> Void

    private static let rates: [Float] = [0.75, 1, 1.25, 1.5, 1.75, 2]

    var body: some View {
        NavigationStack {
            if let queue = playback.queue {
                content(queue)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button { dismiss() } label: { Image(systemName: "chevron.down").accessibilityLabel("Close") }
                        }
                        ToolbarItemGroup(placement: .primaryAction) {
                            Button { driving = true } label: {
                                Image(systemName: "steeringwheel").accessibilityLabel("Driving controls")
                            }
                            if let id = queue.item.bookId {
                                Button {
                                    bookmarksBook = BookmarkBook(id: id)
                                } label: {
                                    Image(systemName: "bookmark").accessibilityLabel("Bookmarks")
                                }
                            }
                            Button { showQueue.toggle() } label: {
                                Image(systemName: playback.isBook ? "list.bullet.rectangle" : "list.bullet")
                                    .accessibilityLabel(playback.isBook ? "Chapters" : "Queue")
                            }
                        }
                    }
                    .background(Theme.background)
            } else {
                Text("Nothing is playing.").foregroundStyle(Theme.muted)
            }
        }
        .presentationDragIndicator(.visible)
        .fullScreenCover(isPresented: $driving) { DrivingPlayerView() }
        .sheet(item: $bookmarksBook) { book in SpokenBookmarksView(bookId: book.id) }
    }

    @ViewBuilder
    private func content(_ queue: PlaybackQueue) -> some View {
        if showQueue {
            QueueList()
        } else {
            GeometryReader { bounds in
                ScrollView {
                    VStack(spacing: 16) {
                        CoverArt(title: queue.item.collection ?? queue.item.title, book: playback.isBook, item: queue.item.cover)
                            .aspectRatio(playback.isBook ? bookRatio : 1, contentMode: .fit)
                            .frame(maxWidth: 360, maxHeight: min(360, max(100, bounds.size.height - 390)))
                        VStack(spacing: 6) {
                            Text(cueTitle(queue)).font(Theme.serif(24)).foregroundStyle(Theme.ivory).multilineTextAlignment(.center)
                            playerCredits(queue.item)
                            if playback.failed { Text("Couldn’t play this track.").foregroundStyle(Theme.error) }
                        }
                        if !playback.isBook {
                            TrackVisualizer(track: queue.item.id).id(queue.item.id)
                            if let artist = queue.item.artistId {
                                ArtistShuffle(artistID: artist, currentID: queue.item.id).id(queue.item.id)
                            }
                        }
                        seekBar
                        controls(queue)
                        if let voice = playback.voice, let book = queue.item.bookId {
                            VoiceCleanupControl(voice: voice, book: book, isPlaying: playback.isPlaying)
                        }
                        if playback.isBook { QuickAudioBookmark() } else { MoveToStories(song: queue.item).id(queue.item.id) }
                        SwitchPlaybackQueue()
                        HStack(spacing: 20) {
                            if playback.isBook { speed }
                            SleepMenu()
                            if playback.isBook { RepeatButton() }
                        }
                    }
                    .padding(16)
                    .frame(minHeight: bounds.size.height)
                }
            }
        }
    }

    @ViewBuilder
    private func playerCredits(_ item: QueueItem) -> some View {
        if let artist = item.artist {
            if let book = item.bookId {
                credit(artist, route: .storyAuthor(book, artist))
            } else if let id = item.artistId {
                credit(artist, route: .artist(id, artist))
            } else {
                Text(artist).foregroundStyle(Theme.muted)
            }
        }
        if let collection = item.collection {
            if let book = item.bookId {
                credit(collection, route: .collection(ShelfEntry(id: book, title: collection, artist: item.artist, isBook: true)))
            } else if let album = item.albumId {
                credit(collection, route: .collection(ShelfEntry(id: album, title: collection, artist: item.artist, isBook: false)))
            } else {
                Text(collection).foregroundStyle(Theme.muted)
            }
        }
    }

    private func credit(_ label: String, route: LibraryRoute) -> some View {
        Button { open(route) } label: {
            Text(label).foregroundStyle(Theme.gold).multilineTextAlignment(.center)
        }
        .buttonStyle(.plain)
    }

    private func cueTitle(_ queue: PlaybackQueue) -> String {
        guard playback.isBook, let index = playback.currentCue, playback.cues.indices.contains(index) else { return queue.item.title }
        return playback.cues[index].title
    }

    private var seekBar: some View {
        VStack(spacing: 4) {
            Slider(
                value: Binding(
                    get: { scrubbing ?? Double(playback.positionMs) },
                    set: { scrubbing = $0 }
                ),
                in: 0...Double(max(playback.durationMs, 1)),
                onEditingChanged: { editing in
                    if !editing, let target = scrubbing {
                        playback.seek(to: Int64(target))
                        scrubbing = nil
                    }
                }
            )
            .tint(Theme.gold)
            HStack {
                Text(elapsedTime(Int64(scrubbing ?? Double(playback.positionMs))))
                Spacer()
                Text("-" + elapsedTime(max(0, playback.durationMs - Int64(scrubbing ?? Double(playback.positionMs)))))
            }
            .font(.caption.monospacedDigit())
            .foregroundStyle(Theme.muted)
            if scrubbing == nil, playback.remainingTimeMs > 0 {
                Text("\(elapsedTime(playback.remainingTimeMs)) left in queue at \(Self.label(playback.rate))")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(Theme.muted)
            }
        }
    }

    private func controls(_ queue: PlaybackQueue) -> some View {
        HStack(spacing: 10) {
            if playback.isBook {
                control("gobackward.15", "Back 15 seconds") { playback.skip(seconds: -15) }
            } else {
                control(queue.shuffled ? "shuffle.circle.fill" : "shuffle", "Shuffle") { playback.setShuffle(!queue.shuffled) }
            }
            control("backward.fill", "Previous") { playback.previous() }
            Button { playback.togglePlay() } label: {
                Image(systemName: playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 64))
                    .foregroundStyle(Theme.gold)
                    .accessibilityLabel(playback.isPlaying ? "Pause" : "Play")
            }
            control("forward.fill", "Next") { playback.next() }.disabled(!queue.hasNext && playback.repeatMode != .all)
            if playback.isBook {
                control("goforward.30", "Forward 30 seconds") { playback.skip(seconds: 30) }
            } else {
                RepeatButton()
            }
        }
        .foregroundStyle(Theme.ivory)
    }

    private func control(_ image: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: image).font(.title2).frame(width: 44, height: 44).accessibilityLabel(label)
        }
    }

    private var speed: some View {
        Menu {
            ForEach(Self.rates, id: \.self) { rate in
                Button { playback.setRate(rate) } label: {
                    if rate == playback.rate { Label(Self.label(rate), systemImage: "checkmark") } else { Text(Self.label(rate)) }
                }
            }
        } label: {
            Label(Self.label(playback.rate), systemImage: "speedometer").foregroundStyle(Theme.muted)
        }
    }

    private static func label(_ rate: Float) -> String {
        rate == rate.rounded() ? "\(Int(rate))×" : String(format: "%g×", rate)
    }
}

/** The queue in play order, or a book's parts and chapters; tapping one jumps there. */
private struct QueueList: View {
    @Environment(PlaybackModel.self) private var playback

    var body: some View {
        let cues = playback.cues
        let active = playback.currentCue
        ScrollViewReader { proxy in
            List(Array(cues.enumerated()), id: \.offset) { index, cue in
                Button { playback.jump(to: cue) } label: {
                    HStack(spacing: 12) {
                        if index == active {
                            Image(systemName: "play.fill").foregroundStyle(Theme.gold)
                        } else {
                            Text("\(index + 1)").font(.caption.monospacedDigit()).foregroundStyle(Theme.muted)
                        }
                        Text(cue.title).foregroundStyle(Theme.ivory).lineLimit(2)
                    }
                }
                .contextMenu {
                    if !playback.isBook {
                        Button("Move up") { playback.moveTrack(from: index, to: index - 1) }.disabled(index == 0)
                        Button("Move down") { playback.moveTrack(from: index, to: index + 1) }.disabled(index + 1 == cues.count)
                        if index != active {
                            Button("Remove from queue", role: .destructive) { playback.removeTrack(at: index) }
                        }
                    }
                }
                .listRowBackground(index == active ? Theme.surfaceVariant : Theme.background)
                .id(index)
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .onAppear { if let active { proxy.scrollTo(active, anchor: .center) } }
        }
    }
}
