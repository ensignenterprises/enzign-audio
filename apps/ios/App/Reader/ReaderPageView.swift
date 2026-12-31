import AVFoundation
import EnzignCore
import SwiftUI

struct ReaderPageView: View {
    let model: ReaderModel
    let source: ReaderOrigin
    let dismissPlayer: (() -> Void)?
    /** What a search of all books found in this one. */
    let sought: Sought?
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
    @State private var showSearch = false
    @State private var search = ReaderSearching()
    @State private var light = ReaderLight()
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
         listenOnOpen: Bool = false, sought: Sought? = nil, dismissPlayer: (() -> Void)? = nil) {
        _listenOnOpen = State(initialValue: listenOnOpen)
        self.model = model
        self.source = source
        self.dismissPlayer = dismissPlayer
        self.sought = sought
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
                if narrator.session === session, let notice = narrator.voiceNotice, !full {
                    Text(notice).font(.footnote)
                }
                if !full {
                    // Something has to be above the page, or its text scrolls on behind the title.
                    if layout == .standard { ReaderToolRow(controls: controls) { wayBack } }
                    else { Rectangle().fill(Theme.surfaceVariant).frame(height: 1) }
                }
                if !follow && speaking {
                    Button("Back to reading spot") {
                        if let at = narrator.position { reveal(at, centered: true) }
                    }.padding(.bottom, 8)
                }
                HStack(spacing: 0) {
                    if layout == .left { ReaderRail(controls: controls, layout: layout, hidden: full) }
                    ReaderChapterView(document: document, chapter: chapter, settings: shownSettings,
                                      session: session, narrator: narrator, request: request, turn: turn, follow: follow,
                                      place: { position }, stopped: speaking || stopped?.chapter != chapter ? nil : stopped,
                                      found: search.shown,
                                      guideTop: $guideTop,
                                      onUserScroll: { if speaking { follow = false } },
                                      scrolled: { scrolled($0, in: document) },
                                      edges: { if edges != $0 { edges = $0 } }, shows: { shows($0) }, leave: leave,
                                      tap: tapped, hold: { held = $0 },
                                      read: read, annotate: { edit = Annotation(mark: $0, existing: $1) })
                        .id(chapter)
                        .background {
                            GeometryReader { geometry in
                                Color.clear.onAppear { area = geometry.size }.onChange(of: geometry.size) { area = geometry.size }
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .overlay(alignment: .topTrailing) { if bookmarked { ReaderPageRibbon().padding(.trailing, 6) } }
                        .overlay(alignment: .bottom) { if layout.isSide, !full { wayBack.padding(.bottom, 8) } }
                    if layout == .right { ReaderRail(controls: controls, layout: layout, hidden: full) }
                }
                if !full { Divider().overlay(Theme.surfaceVariant) }
                ReaderFooter(document: document, session: session, narrator: narrator,
                             screen: screen, chapter: chapter,
                             pages: pages(in: document, chapter: chapter), atEnd: edges.end, following: speaking && follow,
                             finished: session.percent == 100 && !look.holds, scrubber: !full, room: full || layout.isSide, jump: jump)
                if !full, layout == .standard {
                    ReaderPageBar(controls: controls, chapter: chapter, chapters: document.chapters.count) {
                        jump(document.words.position(chapter: $0, block: -1))
                    }
                }
                if !full, layout == .bottom {
                    ReaderToolRow(controls: controls) { wayBack }
                    ReaderBottomBar(controls: controls)
                }
            } else if session.failure == nil {
                ProgressView().tint(ink)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .modifier(ReaderLit(light: light, chosen: model.settings.brightness))
        .navigationTitle(session.document?.book.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let dismissPlayer {
                ToolbarItem(placement: .cancellationAction) { Button("Done", action: dismissPlayer) }
            }
            ToolbarItemGroup(placement: .primaryAction) {
                if layout == .standard {
                    controls.searchButton.disabled(session.document == nil)
                    controls.contentsButton
                    controls.appearanceButton
                    controls.bookmarkButton
                }
            }
        }
        .toolbar(full ? .hidden : .automatic, for: .navigationBar)
        .sheet(isPresented: $showContents) {
            if let document = session.document {
                ReaderContentsView(document: document, session: session, chapter: shownChapter, jump: jump)
            }
        }
        .sheet(isPresented: $showSearch) {
            if let document = session.document {
                ReaderSearchView(search: search, document: document) { open($0, in: document) }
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
        .sheet(isPresented: $showAppearance, onDismiss: saveTextSize) {
            ReaderAppearanceView(model: model, narrator: narrator, light: light, textSize: $textSize,
                                 shownSize: shownSettings.textSize, saveSize: saveTextSize)
        }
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

    private func finish() {
        if narrator.session === session { narrator.pause() }
        var at = position
        at.percent = 100
        session.move(to: at)
        session.save()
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
            if let query = sought?.query, let document = session.document {
                search.query = query
                if let find = sought?.find, speaking {
                    // The voice reads on where it is and keeps the place, as when scrolling away from it.
                    stopped = nil
                    reveal(document.words.position(ofWord: find.word), centered: true)
                    follow = false
                    search.shown = find
                } else if let find = sought?.find {
                    open(find, in: document)
                } else {
                    showSearch = true
                }
            }
        }
        if listenOnOpen {
            listenOnOpen = false
            if !speaking {
                read(position.percent == 100 ? ReaderPosition(block: -1) : position)
            }
        }
    }

    private var layout: ReaderLayout { model.settings.layout }

    private var controls: ReaderControls {
        let last = shownChapter.map { $0 + 1 == session.document?.chapters.count } ?? true
        return ReaderControls(
            narrator: narrator, speaking: speaking, guide: model.settings.lineGuide, bookmarked: bookmarked,
            canBookmark: bookmarked || session.bookmarks.count < maxReaderBookmarks,
            canTurnBack: shownChapter != 0 || !edges.start, canTurnOn: !last || !edges.end,
            canFinish: session.percent != 100 && !look.holds,
            search: { showSearch = true }, contents: { showContents = true }, appearance: { showAppearance = true },
            bookmark: toggleBookmark, speak: { if speaking { narrator.pause() } else { read(position) } },
            toggleGuide: {
                var settings = model.settings
                settings.lineGuide.toggle()
                model.save(settings)
            }, turn: { turn = ReaderPageTurn(forward: $0) }, finish: finish)
    }

    @ViewBuilder
    private var wayBack: some View {
        if let home = look.home { ReaderWayBack(home: home, back: back, stay: stay) }
    }

    /** In the layouts of other apps the sides of the page turn it. */
    private func tapped(at part: CGFloat) {
        if let forward = layout.turn(at: part) {
            turn = ReaderPageTurn(forward: forward)
        } else {
            withAnimation(.easeOut(duration: 0.15)) { full.toggle() }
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
        search.shown = nil
        show(at)
    }

    /** Shows what a search found in the middle, with the text around it. */
    private func open(_ find: ReaderFind, in document: ReaderDocument) {
        let at = document.words.position(ofWord: find.word)
        showSearch = false
        jump(at)
        reveal(at, centered: true)
        search.shown = find
    }

    private func back() {
        guard let home = look.home else { return }
        look.clear()
        stopped = home
        search.shown = nil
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
