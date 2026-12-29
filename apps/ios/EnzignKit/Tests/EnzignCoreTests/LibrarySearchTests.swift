import EnzignAPI
@testable import EnzignCore
import Foundation
import HTTPTypes
import OpenAPIRuntime
import XCTest

/** A shelf of text books with one on each page, so a list that stops after the first page is noticed. */
private final class FakeShelf: ClientTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var _books = [("lighthouse", "Chapter 1\nAn old bell was lying in the sand by the lighthouse."),
                          ("garden", "Chapter 1\nThe gardener rang a bell. Nobody came to the garden.")]
    private var _downloads = 0
    private var _away = false
    private var _metered = false
    /** Runs when a book was asked for. */
    var afterDownload: @Sendable () async -> Void = {}

    var books: [(String, String)] {
        get { lock.withLock { _books } }
        set { lock.withLock { _books = newValue } }
    }
    var downloads: Int { lock.withLock { _downloads } }
    var metered: Bool {
        get { lock.withLock { _metered } }
        set { lock.withLock { _metered = newValue } }
    }
    var away: Bool {
        get { lock.withLock { _away } }
        set { lock.withLock { _away = newValue } }
    }

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL _: URL, operationID _: String) async throws -> (HTTPResponse, HTTPBody?) {
        if away { throw URLError(.cannotConnectToHost) }
        let path = request.path ?? "", books = books
        var response = HTTPResponse(status: .ok)
        if path.contains("/content") {
            lock.withLock { _downloads += 1 }
            await afterDownload()
            let text = books.first { path.contains("/\($0.0)/") }?.1 ?? ""
            response.headerFields[.contentType] = "application/octet-stream"
            return (response, HTTPBody(text))
        }
        let offset = URLComponents(string: path)?.queryItems?.first { $0.name == "offset" }?.value.flatMap(Int.init) ?? 0
        let items = books.dropFirst(offset).prefix(1).map {
            #"{"id":"\#($0.0)","title":"Shared \#($0.0)","format":"txt","sizeBytes":\#($0.1.utf8.count)}"#
        }
        let next = offset + 1 < books.count ? #","nextOffset":\#(offset + 1)"# : ""
        response.headerFields[.contentType] = "application/json"
        return (response, HTTPBody(#"{"items":[\#(items.joined())]\#(next)}"#))
    }
}

/** Searches the books of this device together with the ones a server shares. */
@MainActor
final class LibrarySearchTests: XCTestCase {
    private var folder = FileManager.default.temporaryDirectory
    private let shelf = FakeShelf()
    private var damaged = false
    private lazy var shared = BookFolder(url: folder.appendingPathComponent("shared"))

    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let text = "Chapter 1\nThe lamp room was dark.\nChapter 2\nThe lamp room was bright."
        try ReaderStore(directory: folder.appendingPathComponent("reader")).importBook(named: "The Quiet Harbor.txt", data: Data(text.utf8))
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: folder) }

    private var kept: Set<String> {
        Set((try? FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent("shared").path)) ?? [])
    }

    private func open() -> LibrarySearching {
        let shared = SharedBooks(client: makeClient(shelf), folder: shared, waitsForWifi: { [shelf] in shelf.metered },
                                 extract: { [damaged] data, _ in if damaged { throw URLError(.cannotDecodeRawData) } else { data } })
        return LibrarySearching(books: SearchableBooks(store: ReaderStore(directory: folder.appendingPathComponent("reader")),
                                                       folder: folder.appendingPathComponent("cache"), server: shared))
    }

    private func ask(_ search: LibrarySearching, _ query: String) async -> [String] {
        search.query = query
        await search.search()
        XCTAssertTrue(search.current)
        return search.finds?.shown.map(\.book.title) ?? []
    }

    func testAPhraseIsFoundInWhicheverBookHasIt() async throws {
        let search = open()
        await search.prepare()
        let harbor = await ask(search, "lamp room")
        XCTAssertEqual(harbor, ["The Quiet Harbor"])
        let find = try XCTUnwrap(search.finds?.shown.first)
        XCTAssertEqual(find.hits.count, 2)
        await search.load(find)
        XCTAssertEqual(search.passages[find.id]?.map(\.chapter), ["Chapter 1", "Chapter 2"])
        XCTAssertEqual(search.passages[find.id]?.first?.snippet, ReaderSnippet(before: "The ", match: "lamp room", after: " was dark."))
        let bells = await ask(search, "bell")
        XCTAssertEqual(bells, ["Shared lighthouse", "Shared garden"])
        XCTAssertEqual(search.passages, [:])
    }

    func testAPhraseRememberedWrongLeadsToTheClosestBook() async {
        let search = open()
        await search.prepare()
        let closest = await ask(search, "an old bell buried in the sand")
        XCTAssertEqual(closest.first, "Shared lighthouse")
        XCTAssertEqual(search.finds?.exact, false)
        let nothing = await ask(search, "purple elephants dancing")
        XCTAssertEqual(nothing, [])
    }

    func testATitleIsFoundToo() async {
        let search = open()
        await search.prepare()
        let harbor = await ask(search, "quiet harb")
        XCTAssertEqual(harbor, ["The Quiet Harbor"])
        XCTAssertEqual(search.finds?.shown.first?.hits, [])
        let garden = await ask(search, "garden")
        XCTAssertEqual(garden.first, "Shared garden")
        XCTAssertTrue(titleHas("Vol. 07 — Café Tales", "cafe tales"))
        XCTAssertFalse(titleHas("The Quiet Harbor", "qui harbor"))
        XCTAssertFalse(titleHas("The Quiet Harbor", " ?"))
    }

    func testSharedBooksAreDownloadedOnceAndGoWithTheServersBook() async throws {
        await open().prepare()
        XCTAssertEqual(shelf.downloads, 2)
        XCTAssertEqual(kept, ["garden.txt", "garden.words", "lighthouse.txt", "lighthouse.words"])
        shelf.books.removeLast()
        let again = open()
        await again.prepare()
        XCTAssertEqual(kept, ["lighthouse.txt", "lighthouse.words"])
        let found = await ask(again, "lighthouse")
        XCTAssertEqual(found, ["Shared lighthouse"])
        await again.load(try XCTUnwrap(again.finds?.shown.first))
        XCTAssertEqual(shelf.downloads, 2, "The text is kept too")
    }

    func testMobileDataIsOnlyUsedWhenAllowed() async {
        shelf.metered = true
        let search = open()
        await search.prepare()
        XCTAssertEqual(shelf.downloads, 0)
        XCTAssertEqual(search.waiting.map(\.title), ["Shared lighthouse", "Shared garden"])
        let harbor = await ask(search, "lamp")
        XCTAssertEqual(harbor, ["The Quiet Harbor"])
        search.useMobileData()
        await search.prepare()
        XCTAssertEqual(shelf.downloads, 2)
        XCTAssertEqual(search.waiting, [])
    }

    func testLeavingTheWifiStopsTheOtherDownloads() async {
        shelf.afterDownload = { [shelf] in shelf.metered = true }
        let search = open()
        await search.prepare()
        XCTAssertEqual(shelf.downloads, 1)
        XCTAssertEqual(search.waiting.map(\.title), ["Shared garden"])
        let garden = await ask(search, "garden")
        XCTAssertEqual(garden, ["Shared garden"], "a book that waits is found by its title")
    }

    func testATextTheSystemDeletedIsNotDownloadedForAList() async throws {
        await open().prepare()
        shelf.metered = true
        try FileManager.default.removeItem(at: folder.appendingPathComponent("shared/lighthouse.txt"))
        let search = open()
        await search.prepare()
        XCTAssertEqual(search.waiting.map(\.title), ["Shared lighthouse"])
        let found = await ask(search, "lighthouse")
        XCTAssertEqual(found, ["Shared lighthouse"])
        await search.load(try XCTUnwrap(search.finds?.shown.first))
        XCTAssertEqual(shelf.downloads, 2)
    }

    func testADamagedBookDoesNotKeepTheOthersFromBeingSearched() async {
        damaged = true
        let search = open()
        await search.prepare()
        XCTAssertFalse(search.unreachable)
        XCTAssertEqual(shelf.downloads, 2, "both were tried")
        XCTAssertEqual(search.unreadable, 2)
        let garden = await ask(search, "garden")
        XCTAssertEqual(garden, ["Shared garden"], "their titles are still found")
    }

    func testAWholeWordComesBeforePartOfAnother() async {
        shelf.books = [("lighthouse", "Chapter 1\nA book of cartography."), ("garden", "Chapter 1\nA book of art.")]
        let search = open()
        await search.prepare()
        let art = await ask(search, "art")
        XCTAssertEqual(art, ["Shared garden"])
        let part = await ask(search, "graphy")
        XCTAssertEqual(part, ["Shared lighthouse"])
    }

    func testNothingIsKeptOnceTheServerWasRemoved() async {
        shelf.afterDownload = { [shared, folder] in
            shared.close()
            try? FileManager.default.removeItem(at: folder.appendingPathComponent("shared"))
        }
        await open().prepare()
        XCTAssertEqual(kept, [])
    }

    func testWithoutTheServerTheDeviceIsSearched() async {
        shelf.away = true
        let search = open()
        await search.prepare()
        XCTAssertTrue(search.unreachable)
        let harbor = await ask(search, "lamp")
        XCTAssertEqual(harbor, ["The Quiet Harbor"])
        shelf.away = false
        await search.prepare()
        XCTAssertFalse(search.unreachable)
        // The same words again only go through the books that are new.
        await search.search()
        let found = await ask(search, "lighthouse")
        XCTAssertEqual(found, ["Shared lighthouse"])
    }

    func testABookWithoutTextIsCountedAndNotDownloadedAgain() async {
        shelf.books.append(("scan", " "))
        let search = open()
        await search.prepare()
        XCTAssertEqual(search.unreadable, 1)
        let before = shelf.downloads, again = open()
        await again.prepare()
        XCTAssertEqual(again.unreadable, 1)
        XCTAssertEqual(shelf.downloads, before)
    }
}
