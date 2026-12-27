import XCTest

/// Walks the app through the App Store pictures and saves each as a PNG on the
/// Mac. Run by store-screenshots.yml, which sets the pairing link, the folder
/// and the titles to open. Not a test: the EnzignArchive scheme leaves it out.
@MainActor
final class StoreScreenshots: XCTestCase {
    private var app: XCUIApplication { XCUIApplication() }
    private var settings: [String: String] { ProcessInfo.processInfo.environment }

    override func setUp() async throws {
        continueAfterFailure = false
    }

    override func tearDown() async throws {
        if testRun?.hasSucceeded == false { try? save("stopped-here") }
    }

    func testStorePictures() throws {
        try pair()
        // Covers can take a while to arrive from a server far away.
        try shoot("01-library", after: 20)

        // Before anything plays, so the bar doesn't cover the chapters.
        tab("Stories").tap()
        try open(title("AUDIOBOOK"))
        try shoot("04-audiobook", after: 8)

        tab("Albums").tap()
        try open(title("ALBUM"))
        try find(title("SONG"))
        try shoot("02-album", after: 8)

        try play(title("SONG"))
        let wave = app.sliders["Seek"].firstMatch
        sleep(15)
        wave.coordinate(withNormalizedOffset: CGVector(dx: 0.38, dy: 0.5)).tap()
        try shoot("03-now-playing", after: 8)
        app.buttons["Close"].tap()

        tab("More").tap()
        try open("Playlists")
        try open(title("PLAYLIST"))
        try shoot("07-playlist", after: 4)

        tab("Stories").tap()
        // A second tap on the selected tab returns to its first page.
        tab("Stories").tap()
        try open("Reader")
        try open("Shared books")
        try find(title("EBOOK"))
        try shoot("06-bookshelf", after: 8)
        try open(title("EBOOK"))
        let listen = app.buttons.matching(NSPredicate(format: "label IN {'Listen', 'Continue listening', 'Listen again'}")).firstMatch
        XCTAssertTrue(listen.waitForExistence(timeout: 30), "The book didn't open")
        sleep(2)
        listen.tap()
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 60), "Read aloud didn't start")
        try shoot("05-reader", after: 20)
    }

    /// The player alone, to see on a smaller iPhone which controls fit.
    func testPlayer() throws {
        try pair()
        tab("Albums").tap()
        try open(title("ALBUM"))
        try play(title("SONG"))
        try shoot("now-playing", after: 4)
    }

    /// A link works once, so a second attempt goes on with the pairing of the first.
    private func pair() throws {
        let done = try folder().appendingPathComponent(".paired")
        if FileManager.default.fileExists(atPath: done.path) {
            app.launch()
        } else {
            app.open(try XCTUnwrap(settings["PAIRING_LINK"].flatMap(URL.init(string:)), "PAIRING_LINK is not set"))
        }
        // Long enough for an admin to approve a phone that paired away from home.
        XCTAssertTrue(tab("Albums").waitForExistence(timeout: 300), "The app didn't pair")
        try Data().write(to: done)
    }

    /// Starts a song and opens the player on it, with its wave.
    private func play(_ song: String) throws {
        try open(song)
        let pause = app.buttons["Pause"].firstMatch
        XCTAssertTrue(pause.waitForExistence(timeout: 60), "The song didn't play")
        // The bar opens the player anywhere left of its button.
        pause.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: -90, dy: 20)).tap()
        XCTAssertTrue(app.buttons["Close"].waitForExistence(timeout: 15), "The player didn't open")
        XCTAssertTrue(app.sliders["Seek"].firstMatch.waitForExistence(timeout: 30), "The song has no wave")
    }

    private func title(_ name: String) throws -> String {
        try XCTUnwrap(settings["SHOW_\(name)"].flatMap { $0.isEmpty ? nil : $0 }, "SHOW_\(name) is not set")
    }

    /// The tab bar is at the bottom on iPhone and at the top on iPad.
    private func tab(_ name: String) -> XCUIElement {
        let bar = app.tabBars.buttons[name].firstMatch
        return bar.exists ? bar : app.buttons[name].firstMatch
    }

    @discardableResult
    private func find(_ label: String) throws -> XCUIElement {
        let match = NSPredicate(format: "label == %@ OR label BEGINSWITH %@", label, label + ",")
        let button = app.buttons.matching(match).firstMatch
        let text = app.staticTexts.matching(match).firstMatch
        for _ in 0..<8 {
            for _ in 0..<10 {
                if button.exists, button.isHittable { return button }
                if text.exists, text.isHittable { return text }
                usleep(300_000)
            }
            app.swipeUp()
        }
        XCTFail("Nothing on this page is called \(label)")
        return text
    }

    private func open(_ label: String) throws {
        try find(label).tap()
    }

    private func shoot(_ name: String, after seconds: UInt32) throws {
        sleep(seconds)
        // Error notices all start this way. None belongs in a store picture.
        let notice = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Couldn’t' OR label BEGINSWITH 'Your server can’t'"))
        XCTAssertEqual(notice.count, 0, "\(name) shows an error notice")
        try save(name)
    }

    private func folder() throws -> URL {
        URL(fileURLWithPath: try XCTUnwrap(settings["PICTURE_FOLDER"], "PICTURE_FOLDER is not set"))
    }

    private func save(_ name: String) throws {
        try XCUIScreen.main.screenshot().pngRepresentation.write(to: folder().appendingPathComponent(name + ".png"))
    }
}
