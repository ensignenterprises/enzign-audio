import AVFoundation
import EnzignCore
import SwiftUI

struct ReaderPageView: View {
    let model: ReaderModel
    let source: ReaderOrigin
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var session = ReaderSession()
    @State private var top: Int?
    @State private var showContents = false
    @State private var showAppearance = false
    @State private var edit: Annotation?
    private let ink = Color(red: 0.22, green: 0.16, blue: 0.12)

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
            if let document = session.document, document.chapters.indices.contains(position.chapter) {
                chapter(document)
                controls(document)
            } else if session.failure == nil {
                ProgressView().tint(ink)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(red: 0.94, green: 0.89, blue: 0.80))
        .navigationTitle(session.document?.book.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Button("Contents and highlights", systemImage: "list.bullet") { showContents = true }
            Button("Text and voice", systemImage: "textformat.size") { showAppearance = true }
        }
        .sheet(isPresented: $showContents) { contents }
        .sheet(isPresented: $showAppearance) { appearance }
        .sheet(item: $edit) { annotation in
            AnnotationEditor(mark: annotation.mark, existing: annotation.existing, session: session)
        }
        .task { await open() }
        .task(id: position) {
            do { try await Task.sleep(for: .seconds(2)) } catch { return }
            session.save()
        }
        .onChange(of: narrator.position) {
            guard let at = narrator.position else { return }
            session.move(chapter: at.chapter, block: at.block)
            top = at.block
        }
        .onChange(of: scenePhase) { if scenePhase != .active { session.save() } }
        .onDisappear {
            narrator.stop()
            session.save()
            model.load()
        }
    }

    private var font: Font {
        let size = CGFloat(model.settings.size.rawValue)
        return model.settings.font == .serif ? .system(size: size, design: .serif) : .system(size: size)
    }

    private func chapter(_ document: ReaderDocument) -> some View {
        let chapter = position.chapter
        let current = document.chapters[chapter]
        return ScrollView {
            Text(current.title).font(Theme.serif(28)).foregroundStyle(ink).padding(.top, 24)
            LazyVStack(alignment: .leading, spacing: 12) {
                ForEach(current.blocks.indices, id: \.self) { index in
                    paragraph(current.blocks[index], index: index)
                }
            }
            .scrollTargetLayout()
            HStack {
                if chapter > 0 {
                    Button("Previous chapter") { go(chapter - 1) }
                }
                Spacer()
                if chapter + 1 < document.chapters.count {
                    Button("Next chapter") { go(chapter + 1) }
                } else {
                    Button("Mark finished") {
                        narrator.stop()
                        session.move(chapter: chapter, block: max(0, current.blocks.count - 1))
                        session.save()
                    }.disabled(position.percent == 100)
                }
            }
            .foregroundStyle(ink)
            .padding(.vertical, 24)
        }
        .padding(.horizontal, 24)
        .frame(maxWidth: 720)
        .scrollPosition(id: $top, anchor: .top)
        .id(chapter)
        .onChange(of: top) {
            if let top, narrator.position == nil, current.blocks.indices.contains(top) {
                session.move(chapter: chapter, block: top)
            }
        }
    }

    private func paragraph(_ block: String, index: Int) -> some View {
        let mark = session.mark(at: index)
        let speaking = narrator.position?.chapter == position.chapter && narrator.position?.block == index
        return Text(block.isEmpty ? " " : block)
            .font(font)
            .foregroundStyle(ink)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(speaking ? Color.cyan.opacity(0.3) : mark != nil ? Color.yellow.opacity(0.5) : .clear)
            .contentShape(Rectangle())
            .onTapGesture {
                guard !block.isEmpty else { return }
                narrator.stop()
                edit = Annotation(mark: mark ?? ReaderMark(chapter: position.chapter, item: index + 1, note: ""),
                                  existing: mark != nil)
            }
            .accessibilityHint("Tap to highlight or add a note")
    }

    private func controls(_ document: ReaderDocument) -> some View {
        HStack {
            Button(narrator.position == nil ? "Read aloud" : "Stop",
                   systemImage: narrator.position == nil ? "speaker.wave.2" : "stop.fill") {
                if narrator.position != nil {
                    narrator.stop()
                } else {
                    app.playback.pause()
                    app.spotify?.remote.pause()
                    app.appleMusic?.pauseForOtherPlayback()
                    narrator.start(document, at: position)
                }
            }
            .disabled(narrator.voices.isEmpty)
            Spacer()
            Text("\(position.percent)%").monospacedDigit()
            Button("Voice") { showAppearance = true }
        }
        .padding().foregroundStyle(ink)
    }

    private var contents: some View {
        NavigationStack {
            List {
                if let document = session.document {
                    Section("Highlights") {
                        if session.marks.isEmpty { Text("Tap a paragraph to highlight it or add a note.") }
                        ForEach(session.marks, id: \.self) { mark in
                            if document.chapters.indices.contains(mark.chapter), mark.item > 0,
                               document.chapters[mark.chapter].blocks.indices.contains(mark.item - 1) {
                                Button { go(mark.chapter, block: mark.item - 1) } label: {
                                    VStack(alignment: .leading) {
                                        Text(document.chapters[mark.chapter].blocks[mark.item - 1]).lineLimit(2)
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
                                    if index == position.chapter { Image(systemName: "bookmark.fill") }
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
        @Bindable var speaker = narrator
        return NavigationStack {
            Form {
                Picker("Font", selection: Binding(
                    get: { model.settings.font },
                    set: { model.save(ReaderSettings(font: $0, size: model.settings.size)) }
                )) {
                    Text("Serif").tag(ReaderFont.serif)
                    Text("Sans serif").tag(ReaderFont.sansSerif)
                }
                .pickerStyle(.segmented)
                Picker("Size", selection: Binding(
                    get: { model.settings.size },
                    set: { model.save(ReaderSettings(font: model.settings.font, size: $0)) }
                )) {
                    Text("Small").tag(ReaderTextSize.small)
                    Text("Medium").tag(ReaderTextSize.medium)
                    Text("Large").tag(ReaderTextSize.large)
                    Text("Extra large").tag(ReaderTextSize.extraLarge)
                }
                Section("Installed voices") {
                    Picker("Narrator", selection: $speaker.voiceID) {
                        ForEach(narrator.voices, id: \.identifier) { voice in
                            Text("\(voice.name) · \(voice.language)").tag(voice.identifier)
                        }
                    }.pickerStyle(.navigationLink)
                    Text("Download more voices in iOS Accessibility settings. Reading uses this device only.")
                        .font(.footnote)
                }
            }
            .navigationTitle("Text and voice")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear { narrator.refreshVoices() }
        }
        .presentationDetents([.medium, .large])
    }

    private func open() async {
        narrator.refreshVoices()
        await session.open(source, model: model)
        top = position.block
    }

    private func go(_ chapter: Int, block: Int = 0) {
        narrator.stop()
        session.move(chapter: chapter, block: block)
        top = block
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
