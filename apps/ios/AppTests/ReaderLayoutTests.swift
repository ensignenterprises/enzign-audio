@testable import EnzignArchive
import EnzignCore
import SwiftUI
import XCTest

/** Draws the real reader with its buttons in each place, and the sheets it opens. */
@MainActor
final class ReaderLayoutTests: SceneTestCase {
    private var folder = URL.temporaryDirectory

    override func setUp() async throws {
        folder = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: folder) }

    private func shelf() throws -> (ReaderModel, ReaderBook) {
        let store = ReaderStore(directory: folder)
        let chapter = (1...12).map { "Paragraph \($0). " + String(repeating: "Synthetic words fill this line. ", count: 8) }
        let text = (1...3).map { "Chapter \($0)\n" + chapter.joined(separator: "\n") }.joined(separator: "\n")
        let book = try store.importBook(named: "The Quiet Harbor.txt", data: Data(text.utf8))
        try store.savePosition(ReaderPosition(chapter: 1, block: 2), book: book.id)
        let model = ReaderModel(store: store)
        model.load()
        return (model, book)
    }

    func testEveryLayoutDrawsThePageAndItsOwnButtons() throws {
        let (model, book) = try shelf()
        let app = AppModel()
        var pictures: Set<Data> = []
        for layout in ReaderLayout.allCases {
            var settings = model.settings
            settings.layout = layout
            model.save(settings)
            let image = try draw("reader-\(layout.rawValue)", wait: 2) {
                NavigationStack { ReaderPageView(model: model, source: .local(book.id)) }.environment(app)
            }
            pictures.insert(try XCTUnwrap(image.pngData()))
        }
        XCTAssertEqual(pictures.count, ReaderLayout.allCases.count)
    }

    func testDrawsTheMenuAndTheSearch() async throws {
        let (model, book) = try shelf()
        try draw("reader-menu", wait: 1) {
            ReaderAppearanceView(model: model, narrator: ReaderNarrator(), light: ReaderLight(), textSize: .constant(nil),
                                 shownSize: 20, saveSize: {})
        }
        let document = try XCTUnwrap(try model.store.document(book.id)), search = ReaderSearching()
        search.query = "paragraph 9"
        await search.search(document)
        XCTAssertEqual(search.finds?.finds.count, 3)
        try draw("reader-search", wait: 1) { ReaderSearchView(search: search, document: document) { _ in } }
    }

    func testDrawsTheSearchOfAllBooks() async throws {
        let (model, _) = try shelf()
        try model.store.importBook(named: "Letters from the Coast.txt",
                                   data: Data("Chapter 1\nParagraph 9 of a letter came late.\nChapter 2\nThe end.".utf8))
        let search = LibrarySearching(books: SearchableBooks(store: model.store, folder: folder.appending(path: "search"), server: nil))
        await search.prepare()
        search.query = "paragraph 9"
        await search.search()
        XCTAssertEqual(search.finds?.shown.map(\.hits.count).sorted(), [1, 3])
        let app = AppModel()
        try await drawLoaded("reader-search-all", wait: .seconds(10), until: { search.passages.count == 2 }) {
            NavigationStack { LibrarySearchView(model: model, session: nil, search: search) }.environment(app)
        }
        XCTAssertEqual(search.passages.count, 2, "The list loads the passages it shows")
        try await drawLoaded("reader-shelf-search", wait: .seconds(3)) {
            NavigationStack { ReaderPageView(model: model, source: .local(model.books[0].id),
                                             sought: Sought(query: "paragraph 9", find: search.finds?.shown.first?.hits.last)) }
                .environment(app)
        }
    }

    func testTheScreenGetsItsOwnLightBack() throws {
        let screen = try scene().screen, light = ReaderLight(), before = screen.brightness
        light.show(20)
        light.show(60)
        light.show(nil)
        XCTAssertEqual(screen.brightness, before, accuracy: 0.01)
        XCTAssertNil(light.percent)
    }
}
