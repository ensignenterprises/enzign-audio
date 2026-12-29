import EnzignCore
import Observation
import SwiftUI

/** The search of the open book. It outlives the sheet, so the next find is one tap away. */
@MainActor
@Observable
final class ReaderSearching {
    var query = ""
    private(set) var finds: ReaderFinds?
    /** The find that is marked on the page. */
    var shown: ReaderFind?
    /** The row to come back to. */
    var opened: ReaderFind?
    private(set) var index: ReaderSearch?
    /** One for the book, however many searches wait for it. */
    @ObservationIgnored private var indexing: Task<ReaderSearch, Never>?

    var isBlank: Bool { query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    /** Whether `finds` belong to what is typed now. Older ones stay in sight, but don't open. */
    var current: Bool { finds?.query == query }

    func search(_ document: ReaderDocument) async {
        let wanted = query
        guard finds?.query != wanted else { return }
        guard !isBlank else {
            finds = nil
            return
        }
        do { try await Task.sleep(for: .milliseconds(150)) } catch { return }
        let building = indexing ?? Task.detached(priority: .userInitiated) { ReaderSearch(document) }
        indexing = building
        let index = await building.value
        self.index = index
        guard !Task.isCancelled else { return }
        let finds = await Task.detached(priority: .userInitiated) { index.find(wanted) }.value
        guard !Task.isCancelled else { return }
        opened = nil
        self.finds = finds
    }
}

struct ReaderSearchView: View {
    @Bindable var search: ReaderSearching
    let document: ReaderDocument
    let open: (ReaderFind) -> Void
    @FocusState private var typing: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                field
                Button("Close", systemImage: "xmark") { dismiss() }
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).foregroundStyle(Theme.muted)
            }
            .padding(.leading, 16).padding(.trailing, 8).padding(.top, 20).padding(.bottom, 8)
            if let finds = search.finds, let index = search.index {
                if finds.finds.isEmpty {
                    Image(systemName: "magnifyingglass").font(.system(size: 44)).foregroundStyle(Theme.muted.opacity(0.5))
                        .accessibilityLabel("Nothing found")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    list(finds, index: index)
                }
            } else if search.isBlank {
                Spacer()
            } else {
                ProgressView().tint(Theme.muted).frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(Theme.surface)
        .presentationDetents([.large])
        .task(id: search.query) { await search.search(document) }
        .onAppear { typing = search.query.isEmpty }
    }

    private var field: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Theme.muted).accessibilityHidden(true)
            TextField("Search this book", text: $search.query, prompt: Text(""))
                .foregroundStyle(Theme.ivory).focused($typing)
                .autocorrectionDisabled().textInputAutocapitalization(.never).submitLabel(.search)
                .frame(minHeight: 44)
            if !search.query.isEmpty {
                Button("Clear", systemImage: "xmark.circle.fill") {
                    search.query = ""
                    typing = true
                }
                .labelStyle(.iconOnly).frame(width: 44, height: 44).foregroundStyle(Theme.muted)
            }
        }
        .padding(.leading, 12)
        .overlay { RoundedRectangle(cornerRadius: 8).stroke(Theme.muted.opacity(0.6)) }
    }

    private func list(_ finds: ReaderFinds, index: ReaderSearch) -> some View {
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 0) {
                Text("\(finds.exact ? "#" : "≈") \(finds.finds.count)")
                    .font(.footnote).monospacedDigit().foregroundStyle(Theme.muted).padding(.horizontal, 20).padding(.vertical, 6)
                    .accessibilityLabel(finds.exact ? "\(finds.finds.count) found" : "\(finds.finds.count) close matches")
                List(finds.finds, id: \.self) { find in
                    ReaderFindRow(find: find, index: index, document: document) {
                        guard search.current else { return }
                        search.opened = find
                        open(find)
                    }
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .scrollDismissesKeyboard(.immediately)
            }
            .onAppear { if let opened = search.opened { proxy.scrollTo(opened, anchor: .center) } }
        }
    }
}

private struct ReaderFindRow: View {
    let find: ReaderFind
    let index: ReaderSearch
    let document: ReaderDocument
    let open: () -> Void

    var body: some View {
        let at = document.words.position(ofWord: find.word), snippet = index.snippet(find)
        Button(action: open) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    (Text(snippet.before) + Text(snippet.match).foregroundStyle(Theme.ivory).bold() + Text(snippet.after))
                        .font(Theme.serif(17)).foregroundStyle(Theme.muted).lineLimit(3)
                    Text(document.chapters[at.chapter].title).font(.footnote).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer()
                Text("\(at.percent)%").font(.footnote).monospacedDigit().foregroundStyle(Theme.muted)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
    }
}
