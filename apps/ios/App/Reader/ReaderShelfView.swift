import EnzignCore
import Observation
import SwiftUI
import UniformTypeIdentifiers

/** The local bookshelf: books imported on this device only. */
@MainActor
@Observable
final class ReaderModel {
    private(set) var books: [ReaderBook] = []
    private(set) var settings = ReaderSettings()
    var failure: String?
    let store: ReaderStore
    var busy = false
    static let types: [UTType] = [.plainText, .pdf, UTType(filenameExtension: "epub") ?? UTType(importedAs: "org.idpf.epub-container")]

    init() {
        var directory = (try? FileManager.default.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
        )) ?? FileManager.default.temporaryDirectory
        directory.appendPathComponent("reader", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Imported books stay on this device, out of iCloud backups.
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? directory.setResourceValues(values)
        store = ReaderStore(directory: directory)
    }

    init(store: ReaderStore) { self.store = store }

    func load() {
        books = (try? store.books()) ?? []
        settings = (try? store.settings()) ?? ReaderSettings()
    }

    func importFile(_ url: URL) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            let data = try await ReaderSource.file(url)
            let text = try await ReaderSource.extract(data, format: url.pathExtension)
            try store.importBook(named: url.lastPathComponent, data: text)
            failure = nil
        } catch {
            failure = Self.message(error)
        }
        load()
    }

    static func message(_ error: Error) -> String {
        switch error {
        case ReaderImportError.tooLarge: "Choose a file up to 32 MiB with at most 8 MiB of text."
        case ReaderImportError.libraryFull: "The shelf holds 100 books. Remove one to add another."
        default: "Couldn’t open this book. Choose UTF-8 text, an unprotected EPUB or a PDF with selectable text."
        }
    }

    func remove(_ book: ReaderBook) {
        try? store.remove(book.id)
        load()
    }

    func save(_ settings: ReaderSettings) {
        self.settings = settings
        try? store.saveSettings(settings)
    }
}

struct ReaderShelfView: View {
    @Environment(AppModel.self) private var app
    @State private var model = ReaderModel()
    @State private var importing = false

    @State private var selected: UUID?
    @State private var listen = false
    @State private var searching = false
    @State private var pull = BookPull()

    private var held: ReaderBook? { listen ? nil : model.books.first { $0.id == selected } }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if let session = app.session {
                    NavigationLink {
                        SharedShelfView(session: session, model: model)
                    } label: {
                        Label("Shared books", systemImage: "person.2")
                    }.padding(.horizontal, 24).padding(.bottom, 16)
                }
                if model.busy { ProgressView("Importing book…").padding(.horizontal, 24).padding(.bottom, 16) }
                if let failure = model.failure {
                    Text(failure).foregroundStyle(Theme.error).padding(.horizontal, 24).padding(.bottom, 16)
                }
                if model.books.isEmpty {
                    BookcaseBay {
                        Text("Import TXT, EPUB or PDF to read offline. Imports stay on this device.")
                            .foregroundStyle(Theme.ivory).multilineTextAlignment(.center)
                            .padding(24).frame(maxHeight: .infinity)
                    }
                    BookcaseBoard()
                }
                ReaderBookshelves(books: model.books, pull: pull, listen: { listen = true; selected = $0.id }) {
                    listen = false
                    selected = $0.id
                }
            }.padding(.vertical, 16)
        }
        .modifier(BookcaseScreen(pull: pull, bookIsOut: held != nil))
        .overlay {
            if let held {
                ReaderBookPreview(book: held, source: .local(held.id), model: model, pull: pull, close: {
                    pull.release()
                    selected = nil
                    model.load()
                }, remove: { model.remove(held) }).id(held.id)
            }
        }
        .navigationTitle(held == nil ? "Reader" : "")
        .navigationBarBackButtonHidden(held != nil)
        .navigationDestination(isPresented: Binding(get: { listen && selected != nil }, set: { if !$0 { selected = nil } })) {
            if let book = model.books.first(where: { $0.id == selected }) {
                ReaderPageView(model: model, source: .local(book.id), listenOnOpen: true)
            }
        }
        .navigationDestination(isPresented: $searching) { LibrarySearchView(model: model, session: app.session) }
        .toolbar {
            // Without a server and any book there is nothing to search.
            if held == nil, app.session != nil || !model.books.isEmpty {
                ToolbarItem(placement: .primaryAction) { SearchAllButton { searching = true } }
            }
            if held == nil {
                ToolbarItem(placement: .primaryAction) {
                    Button("Import a book", systemImage: "plus") { importing = true }
                        .labelStyle(.iconOnly).disabled(model.busy)
                }
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: ReaderModel.types) { result in
            if case let .success(url) = result { Task { await model.importFile(url) } }
        }
        .onAppear { model.load() }
    }
}
