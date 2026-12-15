import EnzignCore
import SwiftUI

/** Reads one chapter at a time and remembers the place on this device. */
struct ReaderPageView: View {
    let model: ReaderModel
    let bookId: UUID
    @State private var document: ReaderDocument?
    @State private var position = ReaderPosition()
    @State private var visible: Set<Int> = []
    @State private var showContents = false
    @State private var showAppearance = false

    var body: some View {
        Group {
            if let document, document.chapters.indices.contains(position.chapter) {
                chapter(document)
            } else if document != nil {
                Text("This book is empty.").foregroundStyle(Theme.muted)
            } else {
                ProgressView()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(red: 0.94, green: 0.89, blue: 0.80))
        .navigationTitle(document?.book.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Button { showContents = true } label: { Image(systemName: "list.bullet").accessibilityLabel("Contents") }
            Button { showAppearance = true } label: { Image(systemName: "textformat.size").accessibilityLabel("Text size") }
        }
        .sheet(isPresented: $showContents) { contents }
        .sheet(isPresented: $showAppearance) { appearance }
        .onAppear(perform: open)
        .onDisappear(perform: save)
    }

    private var font: Font {
        let size = CGFloat(model.settings.size.rawValue)
        return model.settings.font == .serif ? .system(size: size, design: .serif) : .system(size: size)
    }

    private func chapter(_ document: ReaderDocument) -> some View {
        let current = document.chapters[position.chapter]
        let ink = Color(red: 0.22, green: 0.16, blue: 0.12)
        return ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    Text(current.title).font(Theme.serif(28)).foregroundStyle(ink).padding(.bottom, 8)
                    ForEach(Array(current.blocks.enumerated()), id: \.offset) { index, block in
                        Text(block.isEmpty ? " " : block)
                            .font(font)
                            .foregroundStyle(ink)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .id(index)
                            .onAppear { visible.insert(index) }
                            .onDisappear { visible.remove(index) }
                    }
                    HStack {
                        if position.chapter > 0 {
                            Button("Previous chapter") { go(to: position.chapter - 1, in: document) }
                        }
                        Spacer()
                        if position.chapter + 1 < document.chapters.count {
                            Button("Next chapter") { go(to: position.chapter + 1, in: document) }
                        }
                    }
                    .padding(.vertical, 24)
                }
                .padding(24)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .onAppear { proxy.scrollTo(position.block, anchor: .top) }
            .onChange(of: position.chapter) { proxy.scrollTo(0, anchor: .top) }
            .onChange(of: visible) {
                guard let top = visible.min() else { return }
                position.block = top
                position.percent = document.percentage(chapter: position.chapter, block: top)
            }
        }
    }

    private var contents: some View {
        NavigationStack {
            List(Array((document?.chapters ?? []).enumerated()), id: \.offset) { index, chapter in
                Button {
                    if let document { go(to: index, in: document) }
                    showContents = false
                } label: {
                    HStack {
                        Text(chapter.title)
                        Spacer()
                        if index == position.chapter { Image(systemName: "bookmark.fill").foregroundStyle(Theme.gold) }
                    }
                }
            }
            .navigationTitle("Contents")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
    }

    private var appearance: some View {
        NavigationStack {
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
            }
            .navigationTitle("Text")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium])
    }

    private func open() {
        guard document == nil else { return }
        document = try? model.store.document(bookId)
        if let saved = document?.book.position { position = saved }
    }

    private func go(to chapter: Int, in document: ReaderDocument) {
        position = document.select(chapter: chapter, from: position)
        save()
    }

    private func save() {
        try? model.store.savePosition(position, book: bookId)
        model.load()
    }
}
