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
    @State private var scrollPosition: ReaderPosition?
    @State private var listenOnOpen: Bool
    @State private var showContents = false
    @State private var showAppearance = false
    @State private var showVoices = false
    @State private var edit: Annotation?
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
    private var position: ReaderPosition { session.position }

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
                controls
                ReaderChapterView(document: document, chapter: chapter, settings: model.settings,
                                  session: session, narrator: narrator, request: request, follow: follow,
                                  onUserScroll: { if speaking { follow = false } },
                                  scrolled: { session.move(to: $0); scrollPosition = $0 },
                                  read: read, annotate: { edit = Annotation(mark: $0, existing: $1) })
                    .id(chapter)
                navigation(document, chapter: chapter)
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
                Button("Voices", systemImage: "waveform") { showVoices = true }
                Button("Contents and highlights", systemImage: "list.bullet") { showContents = true }
                Button("Text and voice", systemImage: "textformat.size") { showAppearance = true }
            }
        }
        .sheet(isPresented: $showContents) { contents }
        .sheet(isPresented: $showAppearance) { appearance }
        .sheet(isPresented: $showVoices) {
            NavigationStack {
                VoiceLibrary(narrator: narrator)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showVoices = false } } }
            }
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

    private var speaking: Bool { narrator.session === session && narrator.isPlaying }

    private var controls: some View {
        VStack(spacing: 4) {
            if narrator.session === session, let notice = narrator.voiceNotice {
                Text(notice).font(.footnote)
            }
            HStack {
                Button(speaking ? "Pause" : "Read aloud", systemImage: speaking ? "pause.fill" : "speaker.wave.2") {
                    if speaking { narrator.pause() } else { read(position) }
                }.disabled(narrator.voices.isEmpty)
                Spacer()
                Text("\(session.percent)%").monospacedDigit()
                Menu("\(narrator.speed.formatted())×") {
                    ForEach([Float(1), 1.25, 1.5, 2], id: \.self) { value in
                        Button("\(value.formatted())×") { narrator.rate(value) }
                    }
                    Button("Custom speed…") { showAppearance = true }
                }
                Menu {
                    ForEach(ReaderSleep.allCases, id: \.self) { value in
                        Button {
                            narrator.setSleep(value)
                        } label: {
                            if narrator.sleep == value { Label(value.rawValue, systemImage: "checkmark") }
                            else { Text(value.rawValue) }
                        }
                    }
                } label: { Image(systemName: "moon.zzz").accessibilityLabel("Sleep timer") }
            }
            if !follow && speaking {
                Button("Back to reading spot") {
                    if let at = narrator.position { reveal(at, centered: true) }
                }
            }
        }.padding(.horizontal, 20).padding(.vertical, 8)
    }

    private func navigation(_ document: ReaderDocument, chapter: Int) -> some View {
        HStack {
            Button("Previous chapter", systemImage: "chevron.left") { go(chapter - 1) }
                .labelStyle(.iconOnly).disabled(chapter == 0)
            Spacer()
            Text("Chapter \(chapter + 1) of \(document.chapters.count)").font(.caption)
            Spacer()
            if chapter + 1 < document.chapters.count {
                Button("Next chapter", systemImage: "chevron.right") { go(chapter + 1) }.labelStyle(.iconOnly)
            } else {
                Button("Mark finished") {
                    if narrator.session === session { narrator.pause() }
                    var at = position
                    at.percent = 100
                    session.move(to: at)
                    session.save()
                }.disabled(session.percent == 100)
            }
        }.padding()
    }

    private var contents: some View {
        NavigationStack {
            List {
                if let document = session.document {
                    Section("Highlights") {
                        if session.marks.isEmpty { Text("Touch and hold a paragraph to highlight it or add a note.") }
                        ForEach(session.marks, id: \.self) { mark in
                            if document.chapters.indices.contains(mark.chapter), mark.item >= 0,
                               mark.item <= document.chapters[mark.chapter].blocks.count {
                                Button { go(mark.chapter, block: mark.item - 1) } label: {
                                    VStack(alignment: .leading) {
                                        Text(document.words.text(chapter: mark.chapter, block: mark.item - 1)).lineLimit(2)
                                        if !mark.note.isEmpty { Text(mark.note).foregroundStyle(.secondary) }
                                    }
                                }
                            } else {
                                VStack(alignment: .leading) {
                                    Text("Passage unavailable on this device")
                                    if !mark.note.isEmpty { Text(mark.note) }
                                    Button("Remove highlight", role: .destructive) {
                                        session.annotate(mark, remove: true)
                                    }
                                }
                            }
                        }
                    }
                    Section("Chapters") {
                        ForEach(document.chapters.indices, id: \.self) { index in
                            Button { go(index) } label: {
                                HStack {
                                    Text(document.chapters[index].title)
                                    Spacer()
                                    if index == shownChapter { Image(systemName: "bookmark.fill") }
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Contents")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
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
                Picker("Size", selection: Binding(
                    get: { model.settings.size },
                    set: { var settings = model.settings; settings.size = $0; model.save(settings) }
                )) {
                    Text("Small").tag(ReaderTextSize.small)
                    Text("Medium").tag(ReaderTextSize.medium)
                    Text("Large").tag(ReaderTextSize.large)
                    Text("Extra large").tag(ReaderTextSize.extraLarge)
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
                    NavigationLink {
                        VoiceLibrary(narrator: narrator)
                    } label: {
                        LabeledContent("Voices", value: narrator.voices.first { $0.identifier == narrator.voiceID }?.label ?? "")
                    }
                    Text("Narration runs on this device.")
                        .font(.footnote)
                }
            }
            .navigationTitle("Text and voice")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear { narrator.prepareVoices() }
        }
        .presentationDetents([.medium, .large])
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
            if case let .shared(book, _, _) = source, let key = app.session?.connection.storageKey {
                UserDefaults.standard.set(book.id, forKey: "reader.lastShared." + key)
            }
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

    private func read(_ at: ReaderPosition) {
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

    private func go(_ chapter: Int, block: Int = -1) {
        guard let document = session.document else { return }
        let at = document.words.position(chapter: chapter, block: block)
        let keepReading = speaking
        reveal(at, centered: false)
        session.move(to: at)
        if narrator.session === session { narrator.seek(at, play: keepReading) }
        showContents = false
        session.save()
    }
}

private struct AnnotationEditor: View {
    let mark: ReaderMark
    let existing: Bool
    let session: ReaderSession
    @Environment(\.dismiss) private var dismiss
    @State private var note = ""

    var body: some View {
        NavigationStack {
            Form {
                TextField("Optional note", text: $note, axis: .vertical).lineLimit(3...8)
                Text("\(note.unicodeScalars.count) / 512").font(.caption)
                if existing {
                    Button("Remove highlight", role: .destructive) {
                        session.annotate(mark, remove: true)
                        dismiss()
                    }
                }
            }
            .navigationTitle("Highlight")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        var updated = mark
                        updated.note = note
                        session.annotate(updated)
                        dismiss()
                    }.disabled(note.unicodeScalars.count > 512)
                }
            }
        }
        .onAppear { note = mark.note }
        .presentationDetents([.medium, .large])
    }
}
