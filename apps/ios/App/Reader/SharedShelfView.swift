import EnzignAPI
import EnzignCore
import SwiftUI
import UniformTypeIdentifiers

struct SharedShelfView: View {
    let session: LibrarySession
    let model: ReaderModel
    @State private var books: [SharedBook] = []
    @State private var next: Int? = 0
    @State private var loading = false
    @State private var uploading = false
    @State private var source: URL?
    @State private var error: String?

    @State private var selected: UUID?
    @State private var listen = false
    @State private var searching = false
    @State private var pull = BookPull()
    @State private var lastRead: String?
    @State private var ids: [String: UUID] = [:]
    @State private var progress: [String: SharedReading] = [:]

    private var held: (entry: ReaderBook, book: SharedBook)? {
        guard !listen, let entry = metadata.first(where: { $0.id == selected }),
              let book = books.first(where: { ids[$0.id] == entry.id }) else { return nil }
        return (entry, book)
    }

    private var metadata: [ReaderBook] {
        books.compactMap { book in
            guard let id = ids[book.id] else { return nil }
            let progress = progress[book.id]
            let started = progress.map { $0.revision > 0 || $0.chapter > 0 || $0.item > 0 } ?? false
            let opened = book.id == lastRead ? Date(timeIntervalSince1970: 1) :
                started ? Date(timeIntervalSince1970: 0) : Date.distantPast
            return ReaderBook(id: id, title: book.title, position: ReaderPosition(
                chapter: progress?.chapter ?? 0, block: (progress?.item ?? 0) - 1,
                offset: progress?.offset ?? 0, percent: progress?.percent ?? 0
            ), lastOpened: opened, sizeBytes: book.sizeBytes)
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if let error { Text(error).foregroundStyle(Theme.error).padding(.horizontal, 24).padding(.bottom, 16) }
                if let failure = model.failure { Text(failure).foregroundStyle(Theme.error).padding(.horizontal, 24).padding(.bottom, 16) }
                if books.isEmpty && !loading && error == nil {
                    Text("No shared books yet").padding(.horizontal, 24)
                }
                ReaderBookshelves(books: metadata, pull: pull, listen: { listen = true; selected = $0.id }) {
                    listen = false
                    selected = $0.id
                }
                if loading {
                    ProgressView().padding(24)
                } else if next != nil {
                    Button("Load more") { Task { await load() } }.padding(24)
                }
            }.padding(.vertical, 16)
        }
        .modifier(BookcaseScreen(pull: pull, bookIsOut: held != nil))
        .overlay {
            if let held {
                ReaderBookPreview(book: held.entry, source: .shared(held.book, session.sharedBooks, session.unsentPlaces),
                                  model: model, pull: pull, close: {
                    pull.release()
                    selected = nil
                }).id(held.entry.id)
            }
        }
        .navigationDestination(isPresented: Binding(get: { listen && selected != nil }, set: { if !$0 { selected = nil } })) {
            if let entry = metadata.first(where: { $0.id == selected }),
               let book = books.first(where: { ids[$0.id] == entry.id }) {
                ReaderPageView(model: model, source: .shared(book, session.sharedBooks, session.unsentPlaces), listenOnOpen: true)
            }
        }
        .navigationTitle(held == nil ? "Shared books" : "")
        .navigationBarBackButtonHidden(held != nil)
        .navigationDestination(isPresented: $searching) { LibrarySearchView(model: model, session: session) }
        .toolbar {
            if held == nil {
                ToolbarItem(placement: .primaryAction) { SearchAllButton { searching = true } }
            }
            if session.folders.access.isOwner, held == nil {
                ToolbarItem(placement: .primaryAction) {
                    Button("Upload", systemImage: "square.and.arrow.up") { uploading = true }.disabled(loading)
                }
            }
        }
        .fileImporter(isPresented: $uploading, allowedContentTypes: ReaderModel.types) { result in
            if case let .success(url) = result { source = url }
        }
        .confirmationDialog("Share this original file with every profile on your server?",
                            isPresented: Binding(get: { source != nil }, set: { if !$0 { source = nil } }),
                            titleVisibility: .visible, presenting: source) { url in
            Button("Upload \(url.lastPathComponent)") { Task { await upload(url) } }
            Button("Cancel", role: .cancel) {}
        }
        .task {
            lastRead = session.lastSharedBook
            if books.isEmpty { await load() }
            else if let book = books.first(where: { $0.id == lastRead }) { await readProgress(for: [book]) }
        }
        .task(id: books.map(\.id)) { await readProgress(for: books.filter { progress[$0.id] == nil }) }
        .refreshable { await load(refresh: true) }
    }

    private func load(refresh: Bool = false) async {
        guard !loading, let offset = refresh ? 0 : next else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await session.client.listEbooks(query: .init(offset: offset)).ok.body.json
            for book in page.items where ids[book.id] == nil { ids[book.id] = UUID() }
            if refresh { progress = [:] }
            books = (refresh ? [] : books) + page.items
            next = page.nextOffset
            error = nil
        } catch {
            self.error = "Couldn’t load shared books. Pull to refresh."
        }
    }

    private func readProgress(for entries: [SharedBook]) async {
        let client = session.client
        let unsent = session.unsentPlaces
        var missed = false
        for start in stride(from: 0, to: entries.count, by: 4) {
            if Task.isCancelled { return }
            let batch = entries[start..<min(start + 4, entries.count)]
            await withTaskGroup(of: (String, SharedReading?).self) { tasks in
                for book in batch {
                    tasks.addTask {
                        (book.id, try? await client.settledPlace(in: book, unsent: unsent))
                    }
                }
                for await (id, reading) in tasks {
                    if let reading {
                        progress[id] = reading
                    } else {
                        missed = true
                        if let book = batch.first(where: { $0.id == id }), let kept = unsent[book] { progress[id] = kept.place }
                    }
                }
            }
        }
        // Without this a book that didn't load looks as if it was never opened.
        if missed, !Task.isCancelled { error = "Couldn’t load your place in some books. Pull to refresh." }
    }

    private func upload(_ url: URL) async {
        guard !loading else { return }
        loading = true
        do {
            let data = try await ReaderSource.file(url)
            try await session.client.shareBook(filename: url.lastPathComponent, data: data)
            loading = false
            await load(refresh: true)
        } catch {
            loading = false
            self.error = error.serverStatus == 409 ? "A book with this filename already exists." :
                "Couldn’t upload. Choose a TXT, EPUB or PDF up to 32 MiB and check that the server shelf is writable."
        }
    }
}

enum ReaderOrigin {
    case local(UUID)
    case shared(SharedBook, SharedBooks, UnsentPlaces)

    func matches(_ other: ReaderOrigin) -> Bool {
        switch (self, other) {
        case let (.local(left), .local(right)): left == right
        case let (.shared(left, _, _), .shared(right, _, _)): left.id == right.id
        default: false
        }
    }
}
