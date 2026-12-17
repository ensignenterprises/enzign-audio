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

    var body: some View {
        List {
            if let error { Text(error).foregroundStyle(Theme.error) }
            if let failure = model.failure { Text(failure).foregroundStyle(Theme.error) }
            if books.isEmpty && !loading && error == nil {
                Text("No shared books. The server owner can set up an ebook folder.")
            }
            ForEach(books, id: \.id) { book in
                NavigationLink {
                    ReaderPageView(model: model, source: .shared(book, session.client))
                } label: {
                    VStack(alignment: .leading) {
                        Text(book.title)
                        Text(book.format.rawValue.uppercased()).font(.caption).foregroundStyle(Theme.muted)
                    }
                }
            }
            if loading {
                ProgressView()
            } else if next != nil {
                Button("Load more") { Task { await load() } }
            }
        }
        .navigationTitle("Shared books")
        .toolbar {
            if session.folders.access.isOwner {
                Button("Upload", systemImage: "square.and.arrow.up") { uploading = true }.disabled(loading)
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
        .task { if books.isEmpty { await load() } }
        .refreshable { await load(refresh: true) }
    }

    private func load(refresh: Bool = false) async {
        guard !loading, let offset = refresh ? 0 : next else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await session.client.listEbooks(query: .init(offset: offset)).ok.body.json
            books = (refresh ? [] : books) + page.items
            next = page.nextOffset
            error = nil
        } catch {
            self.error = "Couldn’t load shared books. Pull to refresh."
        }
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
    case shared(SharedBook, Client)
}
