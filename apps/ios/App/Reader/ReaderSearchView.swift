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
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                ReaderSearchField(label: "Search this book", query: $search.query)
                Button("Close", systemImage: "xmark") { dismiss() }
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).foregroundStyle(Theme.muted)
            }
            .padding(.leading, 16).padding(.trailing, 8).padding(.top, 20).padding(.bottom, 8)
            if let finds = search.finds {
                if finds.finds.isEmpty {
                    NothingFound()
                } else {
                    list(finds)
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
    }

    private func list(_ finds: ReaderFinds) -> some View {
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 0) {
                Text("\(finds.exact ? "#" : "≈") \(finds.finds.count)")
                    .font(.footnote).monospacedDigit().foregroundStyle(Theme.muted).padding(.horizontal, 20).padding(.vertical, 6)
                    .accessibilityLabel(finds.exact ? "\(finds.finds.count) found" : "\(finds.finds.count) close matches")
                List(finds.finds, id: \.self) { find in
                    ReaderPassageRow(passage: document.passage(find)) {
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

struct NothingFound: View {
    var body: some View {
        Image(systemName: "magnifyingglass").font(.system(size: 44)).foregroundStyle(Theme.muted.opacity(0.5))
            .accessibilityLabel("Nothing found")
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct ReaderSearchField: View {
    let label: String
    @Binding var query: String
    @FocusState private var typing: Bool

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Theme.muted).accessibilityHidden(true)
            TextField(label, text: $query, prompt: Text(""))
                .foregroundStyle(Theme.ivory).focused($typing)
                .autocorrectionDisabled().textInputAutocapitalization(.never).submitLabel(.search)
                .frame(minHeight: 44)
            if !query.isEmpty {
                Button("Clear", systemImage: "xmark.circle.fill") {
                    query = ""
                    typing = true
                }
                .labelStyle(.iconOnly).frame(width: 44, height: 44).foregroundStyle(Theme.muted)
            }
        }
        .padding(.leading, 12)
        .overlay { RoundedRectangle(cornerRadius: 8).stroke(Theme.muted.opacity(0.6)) }
        .onAppear { typing = query.isEmpty }
    }
}

struct ReaderPassageRow: View {
    let passage: ReaderPassage
    let open: () -> Void

    var body: some View {
        let snippet = passage.snippet
        Button(action: open) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    (Text(snippet.before) + Text(snippet.match).foregroundStyle(Theme.ivory).bold() + Text(snippet.after))
                        .font(Theme.serif(17)).foregroundStyle(Theme.muted).lineLimit(3)
                    Text(passage.chapter).font(.footnote).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer()
                Text("\(passage.percent)%").font(.footnote).monospacedDigit().foregroundStyle(Theme.muted)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
    }
}
