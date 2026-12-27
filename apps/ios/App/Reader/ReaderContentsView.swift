import EnzignCore
import SwiftUI

/** Bookmarks, chapters and highlights of the open book. */
struct ReaderContentsView: View {
    let document: ReaderDocument
    let session: ReaderSession
    let chapter: Int?
    let jump: (ReaderPosition) -> Void
    @State private var tab: Tab
    @Environment(\.dismiss) private var dismiss

    private enum Tab: String, CaseIterable {
        case bookmarks = "Bookmarks", chapters = "Chapters", highlights = "Highlights"

        var image: String {
            switch self {
            case .bookmarks: "bookmark"
            case .chapters: "list.bullet"
            case .highlights: "highlighter"
            }
        }
    }

    init(document: ReaderDocument, session: ReaderSession, chapter: Int?, jump: @escaping (ReaderPosition) -> Void) {
        self.document = document
        self.session = session
        self.chapter = chapter
        self.jump = jump
        _tab = State(initialValue: session.bookmarks.isEmpty ? .chapters : .bookmarks)
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                ForEach(Tab.allCases, id: \.self) { item in
                    Button { tab = item } label: {
                        Label("\(count(item))", systemImage: item.image).labelStyle(.titleAndIcon).monospacedDigit()
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(tab == item ? Theme.surfaceVariant : .clear, in: RoundedRectangle(cornerRadius: 8))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(tab == item ? Theme.ivory : Theme.muted)
                    .accessibilityLabel("\(item.rawValue), \(count(item))")
                    .accessibilityAddTraits(tab == item ? .isSelected : [])
                }
                Button("Close", systemImage: "xmark") { dismiss() }
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).foregroundStyle(Theme.muted)
            }
            .padding(.horizontal, 16).padding(.top, 20).padding(.bottom, 8)
            if count(tab) == 0 {
                Image(systemName: tab.image).font(.system(size: 44)).foregroundStyle(Theme.muted.opacity(0.5))
                    .accessibilityLabel("No \(tab.rawValue.lowercased()) yet")
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                list
            }
        }
        .background(Theme.surface)
        .presentationDetents([.medium, .large])
    }

    private func count(_ tab: Tab) -> Int {
        switch tab {
        case .bookmarks: session.bookmarks.count
        case .chapters: document.chapters.count
        case .highlights: session.marks.count
        }
    }

    private var list: some View {
        ScrollViewReader { proxy in
            List {
                switch tab {
                case .bookmarks:
                    ForEach(session.bookmarks, id: \.self) { bookmark in
                        // A bookmark from another copy of the book can be past the end of this one.
                        let at = document.words.position(chapter: bookmark.chapter, block: bookmark.item - 1, offset: bookmark.offset)
                        row(document.words.preview(at), detail: document.chapters[at.chapter].title,
                            figure: "\(at.percent)%", image: "bookmark.fill") { jump(at) }
                    }
                case .chapters:
                    ForEach(document.chapters.indices, id: \.self) { index in
                        row(document.chapters[index].title, figure: "\(readingMinutes(words: document.words.chapterWords(index))) min",
                            chosen: index == chapter) { jump(document.words.position(chapter: index, block: -1)) }
                            .id(index)
                    }
                case .highlights:
                    ForEach(session.marks, id: \.self) { highlight($0) }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .onAppear { if tab == .chapters, let chapter { proxy.scrollTo(chapter, anchor: .center) } }
        }
    }

    @ViewBuilder
    private func highlight(_ mark: ReaderMark) -> some View {
        if document.chapters.indices.contains(mark.chapter), mark.item >= 0,
           mark.item <= document.chapters[mark.chapter].blocks.count {
            let at = document.words.position(chapter: mark.chapter, block: mark.item - 1)
            row(document.words.preview(at), detail: mark.note, figure: "\(at.percent)%") { jump(at) }
        } else {
            VStack(alignment: .leading) {
                Text("Passage unavailable on this device")
                if !mark.note.isEmpty { Text(mark.note) }
                Button("Remove highlight", role: .destructive) { session.annotate(mark, remove: true) }
            }
            .listRowBackground(Color.clear)
        }
    }

    private func row(_ title: String, detail: String = "", figure: String, image: String? = nil, chosen: Bool = false,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if let image { Image(systemName: image).foregroundStyle(Theme.ivory) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(Theme.serif(17)).foregroundStyle(chosen ? Theme.gold : Theme.ivory).lineLimit(2)
                    if !detail.isEmpty { Text(detail).font(.footnote).foregroundStyle(Theme.muted).lineLimit(2) }
                }
                Spacer()
                Text(figure).font(.footnote).monospacedDigit().foregroundStyle(Theme.muted)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .listRowBackground(Color.clear)
    }
}

struct AnnotationEditor: View {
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
