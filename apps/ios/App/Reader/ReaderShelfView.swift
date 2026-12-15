import EnzignCore
import Observation
import SwiftUI
import UniformTypeIdentifiers

/** The local bookshelf: plain-text books imported on this device only. */
@MainActor
@Observable
final class ReaderModel {
    private(set) var books: [ReaderBook] = []
    private(set) var settings = ReaderSettings()
    var failure: String?
    let store: ReaderStore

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

    func importFile(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            guard size <= maxReaderBookBytes else { throw ReaderImportError.tooLarge }
            try store.importBook(named: url.lastPathComponent, data: Data(contentsOf: url))
            failure = nil
        } catch ReaderImportError.tooLarge {
            failure = "This file is larger than 1 MB."
        } catch ReaderImportError.libraryFull {
            failure = "The shelf holds 100 books. Remove one to add another."
        } catch ReaderImportError.invalidText {
            failure = "This file isn’t plain UTF-8 text."
        } catch {
            failure = "Couldn’t import this file."
        }
        load()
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
    @State private var model = ReaderModel()
    @State private var importing = false

    var body: some View {
        List {
            if let failure = model.failure {
                Text(failure).foregroundStyle(Theme.error).listRowBackground(Theme.background)
            }
            if model.books.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "books.vertical").font(.largeTitle).foregroundStyle(Theme.gold)
                    Text("Import a plain-text book to read it here. Books stay on this device.")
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
                            ReaderPageView(model: model, bookId: spine.book.id)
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
            Button { importing = true } label: { Image(systemName: "plus").accessibilityLabel("Import a book") }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.plainText]) { result in
            if case let .success(url) = result { model.importFile(url) }
        }
        .onAppear { model.load() }
    }
}
