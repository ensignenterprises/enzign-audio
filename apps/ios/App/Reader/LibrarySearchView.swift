import EnzignCore
import SwiftUI

/** What to show of a book that was opened from a search of all of them. */
struct Sought: Hashable {
    /** Nil when only the title was found, which opens the book where the reader left it. */
    let query: String?
    /** Nil for the whole list of finds. */
    let find: ReaderFind?
}

struct SearchAllButton: View {
    let search: () -> Void

    var body: some View { Button("Search all books", systemImage: "magnifyingglass", action: search).labelStyle(.iconOnly) }
}

/** Searches every book on the shelves, for when the reader forgot which one it was in. */
struct LibrarySearchView: View {
    let model: ReaderModel
    let session: LibrarySession?
    @State private var search: LibrarySearching
    @State private var found: Found?

    private struct Found: Hashable {
        let book: ShelfBook
        let sought: Sought

        static func == (left: Found, right: Found) -> Bool { left.book.id == right.book.id && left.sought == right.sought }
        func hash(into hasher: inout Hasher) {
            hasher.combine(book.id)
            hasher.combine(sought)
        }
    }

    init(model: ReaderModel, session: LibrarySession?, search: LibrarySearching? = nil) {
        self.model = model
        self.session = session
        let folder = URL.cachesDirectory.appending(path: "reader", directoryHint: .isDirectory)
        let shared = session.flatMap { $0.sharedBooks.searchable ? $0.sharedBooks : nil }
        _search = State(initialValue: search ?? LibrarySearching(
            books: SearchableBooks(store: model.store, folder: folder, server: shared)))
    }

    var body: some View {
        VStack(spacing: 0) {
            ReaderSearchField(label: "Search all books", query: $search.query)
                .padding(.horizontal, 16).padding(.vertical, 8)
            LibrarySearchStatus(search: search)
            if let finds = search.finds, !finds.shown.isEmpty {
                list(finds)
            } else if search.isBlank {
                Spacer()
            } else if search.busy || !search.current {
                ProgressView().tint(Theme.muted).frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                NothingFound()
            }
        }
        .background(Theme.surface)
        .navigationTitle("").navigationBarTitleDisplayMode(.inline)
        .task(id: search.round) { await search.prepare() }
        .task(id: search.work) { await search.search() }
        .navigationDestination(item: $found) { found in
            if let source = source(of: found.book) {
                ReaderPageView(model: model, source: source, sought: found.sought)
            }
        }
    }

    private func source(of book: ShelfBook) -> ReaderOrigin? {
        switch book.place {
        case let .local(id): .local(id)
        case let .shared(book): session.map { .shared(book, $0.sharedBooks, $0.unsentPlaces) }
        }
    }

    private func open(_ find: BookFind, at passage: ReaderFind?) {
        guard search.current else { return }
        // A title alone leads to the book, not to an empty list of finds.
        found = Found(book: find.book, sought: Sought(query: find.hits.isEmpty ? nil : search.query, find: passage))
    }

    private func list(_ finds: LibraryFinds) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(finds.exact ? books(finds.shown.count) : "≈ \(books(finds.shown.count))")
                .font(.footnote).monospacedDigit().foregroundStyle(Theme.muted).padding(.horizontal, 20).padding(.vertical, 6)
                .accessibilityLabel("\(finds.exact ? "Found in" : "Close matches in") \(books(finds.shown.count))")
            List {
                ForEach(finds.shown) { find in
                    BookFindRow(find: find) { open(find, at: nil) }
                        .task(id: finds.query) { await search.load(find) }
                        .listRowSeparator(.hidden, edges: .bottom)
                    if let passages = search.passages[find.id] {
                        ForEach(passages, id: \.self) { passage in
                            ReaderPassageRow(passage: passage) { open(find, at: passage.find) }.listRowSeparator(.hidden)
                        }
                    } else if !find.hits.isEmpty {
                        ProgressView().tint(Theme.muted).frame(maxWidth: .infinity, minHeight: 72)
                            .listRowBackground(Color.clear).listRowSeparator(.hidden)
                    }
                }
                if search.unreadable > 0 {
                    Text("\(books(search.unreadable)) without text to search").font(.footnote).foregroundStyle(Theme.muted)
                        .listRowBackground(Color.clear)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .scrollDismissesKeyboard(.immediately)
        }
    }
}

private func books(_ count: Int) -> String { count == 1 ? "1 book" : "\(count) books" }

/** Which books the search can't reach yet, and what to do about it. */
private struct LibrarySearchStatus: View {
    let search: LibrarySearching

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let progress = search.progress {
                HStack(spacing: 12) {
                    ProgressView(value: Double(progress.done), total: Double(progress.of)).tint(Theme.gold)
                    Text("\(progress.done) / \(progress.of)").font(.footnote).monospacedDigit().foregroundStyle(Theme.muted)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Reading new books, \(progress.done) of \(progress.of) done")
            }
            if !search.waiting.isEmpty {
                let size = search.waiting.reduce(0) { $0 + $1.sizeBytes }.formatted(.byteCount(style: .file))
                Button("\(books(search.waiting.count)) · \(size)", systemImage: "arrow.down.to.line") { search.useMobileData() }
                    .frame(minHeight: 44)
                    .accessibilityLabel("Use mobile data to search \(books(search.waiting.count)) more, \(size)")
            }
            if search.unreachable {
                Button("Shared books", systemImage: "arrow.clockwise") { search.tryAgain() }
                    .frame(minHeight: 44)
                    .accessibilityLabel("Couldn’t reach the shared books. Try again")
            }
        }
        .foregroundStyle(Theme.gold)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 20)
    }
}

private struct BookFindRow: View {
    let find: BookFind
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: 12) {
                Image(systemName: find.book.isShared ? "person.2" : "book").foregroundStyle(Theme.gold)
                    .accessibilityLabel(find.book.isShared ? "Shared book" : "Book on this device")
                Text(find.book.title).font(Theme.serif(18)).fontWeight(.semibold).foregroundStyle(Theme.ivory).lineLimit(2)
                Spacer()
                if !find.hits.isEmpty {
                    Text("# \(find.hits.count)").font(.footnote).monospacedDigit().foregroundStyle(Theme.muted)
                        .accessibilityLabel("\(find.hits.count) found")
                }
            }
            .frame(minHeight: 36)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
    }
}
