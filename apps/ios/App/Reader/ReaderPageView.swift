import AVFoundation
import EnzignCore
import SwiftUI

struct ReaderPageView: View {
    let model: ReaderModel
    let source: ReaderOrigin
    let dismissPlayer: (() -> Void)?
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var session: ReaderSession
    @State private var request: ReaderScrollRequest?
    @State private var shownChapter: Int?
    @State private var follow = true
    @State private var turn: ReaderPageTurn?
    @State private var edges = ReaderChapterEdges()
    @State private var textSize: Double?
    @State private var scrollPosition: ReaderPosition?
    @State private var listenOnOpen: Bool
    @State private var showContents = false
    @State private var showAppearance = false
    @State private var edit: Annotation?
    @State private var held: ReaderPosition?
    @State private var look = ReaderLookAround()
    /** The top of the screen while `look` holds the saved place. */
    @State private var looking: ReaderPosition?
    /** Where the reader left off last time, marked until they read past it. */
    @State private var stopped: ReaderPosition?
    @State private var screen = ReaderScreen()
    @State private var bookmarked = false
    @State private var counted = ReaderPageCounter()
    @State private var full = false
    @State private var guideTop: CGFloat = 0
    @State private var area = CGSize.zero
    private let ink = Theme.ivory

    init(model: ReaderModel, source: ReaderOrigin, session: ReaderSession? = nil,
         listenOnOpen: Bool = false, dismissPlayer: (() -> Void)? = nil) {
        _listenOnOpen = State(initialValue: listenOnOpen)
        self.model = model
        self.source = source
        self.dismissPlayer = dismissPlayer
        _session = State(initialValue: session ?? ReaderSession())
    }

    private struct Annotation: Identifiable {
        let id = UUID()
        let mark: ReaderMark
        let existing: Bool
    }

    private var narrator: ReaderNarrator { app.narrator }
    /** The place on screen. */
    private var position: ReaderPosition { look.holds ? looking ?? session.position : session.position }

    var body: some View {
        VStack(spacing: 0) {
            if let failure = session.failure {
                Text(failure).foregroundStyle(ink).padding()
                if !session.conflict {
                    Button("Try again") {
                        if session.document == nil { Task { await open() } } else { session.save() }
                    }.foregroundStyle(ink)
                }
            }
            if let document = session.document, let chapter = shownChapter, let request {
                if !full { tools }
                if !follow && speaking {
                    Button("Back to reading spot") {
                        if let at = narrator.position { reveal(at, centered: true) }
                    }.padding(.bottom, 8)
                }
                ReaderChapterView(document: document, chapter: chapter, settings: shownSettings,
                                  session: session, narrator: narrator, request: request, turn: turn, follow: follow,
                                  place: { position }, stopped: speaking || stopped?.chapter != chapter ? nil : stopped,
                                  guideTop: $guideTop,
                                  onUserScroll: { if speaking { follow = false } },
                                  scrolled: { scrolled($0, in: document) },
                                  edges: { if edges != $0 { edges = $0 } }, shows: { shows($0) }, leave: leave,
                                  tap: { withAnimation(.easeOut(duration: 0.15)) { full.toggle() } }, hold: { held = $0 },
                                  read: read, annotate: { edit = Annotation(mark: $0, existing: $1) })
                    .id(chapter)
                    .background {
                        GeometryReader { geometry in
                            Color.clear.onAppear { area = geometry.size }.onChange(of: geometry.size) { area = geometry.size }
                        }
                    }
                    .overlay(alignment: .topTrailing) { if bookmarked { ReaderPageRibbon().padding(.trailing, 6) } }
                if !full { Divider().overlay(Theme.surfaceVariant) }
                ReaderFooter(document: document, session: session, narrator: narrator,
                             screen: screen, chapter: chapter,
                             pages: pages(in: document, chapter: chapter), atEnd: edges.end, following: speaking && follow,
                             finished: session.percent == 100 && !look.holds, scrubber: !full, jump: jump)
                if !full { navigation(document, chapter: chapter) }
            } else if session.failure == nil {
                ProgressView().tint(ink)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .navigationTitle(session.document?.book.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let dismissPlayer {
                ToolbarItem(placement: .cancellationAction) { Button("Done", action: dismissPlayer) }
            }
            ToolbarItemGroup(placement: .primaryAction) {
                Button("Bookmarks and chapters", systemImage: "list.bullet") { showContents = true }
                Button("Text and voice", systemImage: "textformat.size") { showAppearance = true }
                Button("Bookmark", systemImage: bookmarked ? "bookmark.fill" : "bookmark", action: toggleBookmark)
                    .accessibilityAddTraits(bookmarked ? .isSelected : [])
                    .disabled(!bookmarked && session.bookmarks.count >= maxReaderBookmarks)
            }
        }
        .toolbar(full ? .hidden : .automatic, for: .navigationBar)
        .sheet(isPresented: $showContents) {
            if let document = session.document {
                ReaderContentsView(document: document, session: session, chapter: shownChapter, jump: jump)
            }
        }
        .confirmationDialog("Paragraph", isPresented: Binding(get: { held != nil }, set: { if !$0 { held = nil } }),
                            presenting: held) { at in
            Button("Read from here") { read(at) }.disabled(narrator.voices.isEmpty)
            Button("Highlight") {
                let mark = session.mark(chapter: at.chapter, block: at.block)
                edit = Annotation(mark: mark ?? ReaderMark(chapter: at.chapter, item: at.block + 1, note: ""), existing: mark != nil)
            }
        }
        .sheet(isPresented: $showAppearance, onDismiss: saveTextSize) { appearance }
        .sheet(item: $edit) { annotation in
            AnnotationEditor(mark: annotation.mark, existing: annotation.existing, session: session)
        }
        .task { await open() }
        .task(id: scrollPosition) {
            guard scrollPosition != nil else { return }
            do { try await Task.sleep(for: .milliseconds(350)) } catch { return }
            session.save()
        }
        .task(id: speaking && look.home != nil) {
            // A voice that has read on for a while isn't just looking around either.
            while speaking, look.home != nil, let document = session.document {
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
                if let at = narrator.position { moved(at, in: document) }
            }
        }
        .onChange(of: session.bookmarks) { bookmarked = hasBookmark }
        .onChange(of: narrator.chapter) {
            guard speaking, follow, let at = narrator.position, at.chapter != shownChapter else { return }
            reveal(at, centered: true)
        }
        .onChange(of: scenePhase) { if scenePhase != .active { session.save() } }
        .onAppear { app.readerPageVisible = true }
        .onDisappear {
            app.readerPageVisible = false
            session.save()
            model.load()
        }
    }

    /** The slider changes the page while it moves, and saves when it stops. */
    private var shownSettings: ReaderSettings {
        var settings = model.settings
        if let textSize { settings.textSize = Int(textSize.rounded()) }
        return settings
    }

    private func saveTextSize() {
        guard textSize != nil else { return }
        model.save(shownSettings)
        textSize = nil
    }

    private var speaking: Bool { narrator.session === session && narrator.isPlaying }

    private func navigation(_ document: ReaderDocument, chapter: Int) -> some View {
        HStack {
            Button("Previous chapter", systemImage: "backward.end") { jump(document.words.position(chapter: chapter - 1, block: -1)) }
                .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(chapter == 0)
            Spacer()
            pageButton("Page up", image: "chevron.up", forward: false).disabled(chapter == 0 && edges.start)
            Spacer()
            pageButton("Page down", image: "chevron.down", forward: true)
                .disabled(chapter + 1 == document.chapters.count && edges.end)
            Spacer()
            if chapter + 1 < document.chapters.count {
                Button("Next chapter", systemImage: "forward.end") { jump(document.words.position(chapter: chapter + 1, block: -1)) }
                    .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            } else {
                Button("Mark finished", systemImage: "checkmark.circle") {
                    if narrator.session === session { narrator.pause() }
                    var at = position
                    at.percent = 100
                    session.move(to: at)
                    session.save()
                }.labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).disabled(session.percent == 100 || look.holds)
            }
        }.padding(.horizontal, 12).padding(.vertical, 4)
    }

    private func pageButton(_ title: String, image: String, forward: Bool) -> some View {
        Button { turn = ReaderPageTurn(forward: forward) } label: {
            Image(systemName: image).font(.title3)
                .frame(width: 64, height: 48)
                .contentShape(Rectangle())
                .overlay { RoundedRectangle(cornerRadius: 8).stroke(Theme.muted.opacity(0.6)) }
        }
        .accessibilityLabel(title)
    }

    private var appearance: some View {
        return NavigationStack {
            Form {
                Picker("Font", selection: Binding(
                    get: { model.settings.font },
                    set: { var settings = model.settings; settings.font = $0; model.save(settings) }
                )) {
                    Text("Serif").tag(ReaderFont.serif)
                    Text("Sans serif").tag(ReaderFont.sansSerif)
                }
                .pickerStyle(.segmented)
                VStack {
                    Text("\(shownSettings.textSize)").font(.title3).monospacedDigit().accessibilityHidden(true)
                    Slider(value: Binding(get: { Double(shownSettings.textSize) }, set: { textSize = $0 }),
                           in: Double(ReaderSettings.textSizes.lowerBound)...Double(ReaderSettings.textSizes.upperBound), step: 1) {
                        Text("Text size")
                    } minimumValueLabel: {
                        Text("A").font(.system(size: 16, design: .serif))
                    } maximumValueLabel: {
                        Text("A").font(.system(size: 34, design: .serif))
                    } onEditingChanged: { editing in
                        if !editing { saveTextSize() }
                    }
                    .accessibilityValue("\(shownSettings.textSize)")
                }
                Toggle("Dim words already read", isOn: Binding(
                    get: { model.settings.dimRead },
                    set: { var settings = model.settings; settings.dimRead = $0; model.save(settings) }
                ))
                Slider(value: Binding(get: { narrator.speed }, set: { narrator.rate($0) }), in: 0.5...3, step: 0.25) {
                    Text("Narration speed")
                }
                Text("\(narrator.speed.formatted())×")
                Section("Narration") {
                    ReaderVoiceChoices(narrator: narrator)
                    Picker("All voices", selection: Binding(get: { narrator.voiceID }, set: narrator.chooseVoice)) {
                        ForEach(narrator.voices, id: \.identifier) { voice in
                            Text(voice.label).tag(voice.identifier)
                        }
                    }.pickerStyle(.navigationLink)
                    Text("Narration runs on this device.")
                        .font(.footnote)
                }
            }
            .navigationTitle("Text and voice")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear { narrator.prepareVoices() }
        }
        .presentationDetents([.medium, .large])
        // The page behind stays bright, to show each size while the slider moves.
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
    }

    private func open() async {
        narrator.prepareVoices()
        if let active = narrator.session, active.origin?.matches(source) == true {
            if active.conflict { narrator.stop() }
            else { session = active }
        }
        await session.open(source, model: model)
        guard session.document != nil, !Task.isCancelled else { return }
        if shownChapter == nil {
            if case let .shared(book, _, _) = source {
                app.session?.lastSharedBook = book.id
            }
            if position.percent > 0, !listenOnOpen { stopped = position }
            reveal(position, centered: false)
            session.opened()
        }
        if listenOnOpen {
            listenOnOpen = false
            if !speaking {
                read(position.percent == 100 ? ReaderPosition(block: -1) : position)
            }
        }
    }

    private var tools: some View {
        VStack(spacing: 0) {
            if narrator.session === session, let notice = narrator.voiceNotice {
                Text(notice).font(.footnote)
            }
            ReaderToolRow(narrator: narrator, speaking: speaking, guide: model.settings.lineGuide, home: look.home,
                          speak: { if speaking { narrator.pause() } else { read(position) } },
                          toggleGuide: {
                              var settings = model.settings
                              settings.lineGuide.toggle()
                              model.save(settings)
                          }, back: back, stay: stay, customSpeed: { showAppearance = true })
        }
    }

    private func shows(_ span: ReaderSpan) {
        screen.span = span
        if bookmarked != hasBookmark { bookmarked = hasBookmark }
    }

    private var hasBookmark: Bool {
        guard let words = session.document?.words, let span = screen.span, span.top.chapter == shownChapter else { return false }
        return session.bookmarks.contains { span.contains(words.position($0)) }
    }

    private func toggleBookmark() {
        guard let span = screen.span else { return }
        session.toggleBookmark(on: span, at: speaking && follow ? narrator.position ?? span.top : span.top)
    }

    private func pages(in document: ReaderDocument, chapter: Int) -> ReaderPages {
        counted.pages(in: document, chapter: chapter, settings: shownSettings, area: area)
    }

    private func read(_ at: ReaderPosition) {
        look.clear()
        stopped = nil
        reveal(at, centered: true)
        session.move(to: at)
        narrator.start(session, at: at)
        session.save()
    }

    private func reveal(_ at: ReaderPosition, centered: Bool) {
        follow = true
        shownChapter = at.chapter
        request = ReaderScrollRequest(position: at, centered: centered)
    }

    private func scrolled(_ at: ReaderPosition, in document: ReaderDocument) {
        if let stopped, stopped.chapter != at.chapter || stopped.block < at.block { self.stopped = nil }
        moved(at, in: document)
        if look.holds {
            looking = at
        } else {
            session.move(to: at)
            scrollPosition = at
        }
    }

    /** Counts in pages of the chapter that was read, which isn't the one at `at` after its last page. */
    private func moved(_ at: ReaderPosition, in document: ReaderDocument, from read: Int? = nil) {
        guard look.home != nil else { return }
        let chapter = read ?? at.chapter
        let pageWords = document.words.chapterWords(chapter) / pages(in: document, chapter: chapter).count
        look.moved(toWord: document.words.wordNumber(at), pageWords: pageWords)
    }

    /** Past the edge of a chapter. The voice reads on where it is, as when scrolling away from it. */
    private func leave(forward: Bool) {
        guard let chapter = shownChapter, let at = session.document?.pastChapter(chapter, forward: forward) else { return }
        guard speaking else {
            // Short chapters are read by turning, without a scroll.
            if let document = session.document { moved(at, in: document, from: chapter) }
            return show(at, centered: !forward)
        }
        reveal(at, centered: !forward)
        follow = false
    }

    /** Looks at another part of the book, with one tap to come back. */
    private func jump(_ at: ReaderPosition) {
        guard let document = session.document else { return }
        look.jump(from: speaking ? narrator.position ?? position : position,
                  toWord: document.words.wordNumber(at), speaking: speaking)
        stopped = nil
        show(at)
    }

    private func back() {
        guard let home = look.home else { return }
        look.clear()
        stopped = home
        show(home)
    }

    private func stay() {
        let at = position, held = look.holds
        look.clear()
        if held { save(at, playing: false) }
    }

    /** While looking around, the saved place and a paused voice stay behind. */
    private func show(_ at: ReaderPosition, centered: Bool = false) {
        let keepReading = speaking
        reveal(at, centered: centered)
        // Back into the chapter before, the guide goes on from the last lines.
        guideTop = centered ? .greatestFiniteMagnitude : 0
        showContents = false
        if look.holds { looking = at } else { save(at, playing: keepReading) }
    }

    private func save(_ at: ReaderPosition, playing: Bool) {
        session.move(to: at)
        if narrator.session === session { narrator.seek(at, play: playing) }
        session.save()
    }
}
