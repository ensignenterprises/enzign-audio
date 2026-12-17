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
        case ReaderImportError.tooLarge: "Choose a file up to 32 MiB with at most 1 MiB of text."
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

    var body: some View {
        List {
            if let session = app.session {
                NavigationLink {
                    SharedShelfView(session: session, model: model)
                } label: {
                    Label("Shared books", systemImage: "person.2")
                }
                .listRowBackground(Theme.background)
            }
            if model.busy { ProgressView("Importing book…") }
            if let failure = model.failure {
                Text(failure).foregroundStyle(Theme.error).listRowBackground(Theme.background)
            }
            if model.books.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "books.vertical").font(.largeTitle).foregroundStyle(Theme.gold)
                    Text("Import TXT, EPUB or PDF to read offline. Imports stay on this device.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(Theme.muted)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 40)
                .listRowBackground(Theme.background)
            }
            ForEach(readerShelves(model.books)) { shelf in
                Section(shelf.title) {
                    ForEach(shelf.books, id: \.book.id) { spine in
                        NavigationLink {
                            ReaderPageView(model: model, source: .local(spine.book.id))
                        } label: {
                            HStack(spacing: 14) {
                                CoverArt(title: spine.book.title, book: true).frame(width: 36, height: 52)
                                VStack(alignment: .leading) {
                                    Text(spine.book.title).foregroundStyle(Theme.ivory)
                                    Text((spine.volume.map { "Volume \($0) · " } ?? "") + "\(spine.book.position.percent)% read")
                                        .font(.caption).foregroundStyle(Theme.muted)
                                }
                            }
                        }
                        .swipeActions {
                            Button("Remove", role: .destructive) { model.remove(spine.book) }
                        }
                        .listRowBackground(Theme.background)
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .navigationTitle("Reader")
        .toolbar {
            Button { importing = true } label: { Image(systemName: "plus").accessibilityLabel("Import a book") }.disabled(model.busy)
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: ReaderModel.types) { result in
            if case let .success(url) = result { Task { await model.importFile(url) } }
        }
        .onAppear { model.load() }
    }
}
