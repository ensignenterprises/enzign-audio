@testable import EnzignArchive
import EnzignCore
import SwiftUI
import XCTest

/** Draws the real shelves. CI keeps the pictures, since most contributors have no Mac to look at them on. */
@MainActor
final class BookshelfTests: XCTestCase {
    private func book(_ title: String, percent: Int = 0, bytes: Int64 = 400_000) -> ReaderBook {
        ReaderBook(id: UUID(), title: title, position: ReaderPosition(chapter: 0, block: 0, offset: 0, percent: percent),
                   lastOpened: percent > 0 ? Date(timeIntervalSince1970: Double(percent)) : .distantPast, sizeBytes: bytes)
    }

    func testThePicturesShipWithTheApp() {
        for picture in ShelfPicture.allCases {
            XCTAssertNotNil(picture.image, picture.rawValue)
        }
    }

    func testDrawsTheShelvesAndABookBeingOpened() throws {
        let books = [book("Book of Mormon", percent: 62), book("Walden", percent: 8), book("Moby-Dick"),
                     book("Pilgrim’s Progress"), book("Treasure Island"),
                     book("Vol. 07 — Journal of Discourses - Part 1 of 2", percent: 31),
                     book("Vol. 07 — Journal of Discourses - Part 2 of 2")]
            + (1...6).map { book("Vol. 0\($0) — Journal of Discourses") }
        let pull = BookPull()
        let shelf = try draw("shelf", height: 1000) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ReaderBookshelves(books: books, pull: pull, listen: { _ in }, open: { _ in })
                }
            }.modifier(BookcaseScreen(pull: pull, bookIsOut: false))
        }
        XCTAssertEqual(try plates(shelf), 3, "Continue reading, the set, and the other books")
        let spot = ShelfSpot(frame: CGRect(x: 100, y: 400, width: 38, height: 178), faceOut: false)
        let stage = BookStage(size: CGSize(width: 393, height: 760), spot: spot)
        for (name, title) in [("journal", books[5]), ("plain", books[3])] {
            for (step, time) in [("1-pulled", 0.2), ("2-turned", 0.55), ("3-opening", 0.7), ("4-open", 1)] {
                try draw("\(name)-\(step)") {
                    HeldBook(entry: ReaderSpine(title), session: ReaderSession(), stage: stage, pose: stage.pose(time))
                        .background { BookcaseBackdrop() }
                }
            }
        }
    }

    /** Two books that differ only in the title on the front look the same once that front has turned over. */
    func testTheTitleIsGoneFromTheOpenCover() throws {
        let names = (1...400).map { "Tale \($0)" }
        func seed(_ name: String) -> UInt32 { readerCoverHash(name.lowercased()) }
        let first = names[0]
        let twin = try XCTUnwrap(names.dropFirst().first {
            seed($0) % 2 == seed(first) % 2 && (seed($0) >> 8) % 7 == (seed(first) >> 8) % 7
        })
        let stage = BookStage(size: CGSize(width: 393, height: 760), spot: nil)
        func leftHalf(_ title: String, _ time: Double) throws -> Data {
            let image = try draw("title-\(title == first ? "a" : "b")-\(time)") {
                HeldBook(entry: ReaderSpine(book(title)), session: ReaderSession(), stage: stage, pose: stage.pose(time))
                    .background(Color.black)
            }
            let whole = try XCTUnwrap(image.cgImage)
            let half = try XCTUnwrap(whole.cropping(to: CGRect(x: 0, y: 0, width: whole.width * 48 / 100, height: whole.height)))
            return try XCTUnwrap(UIImage(cgImage: half).pngData())
        }
        XCTAssertNotEqual(try leftHalf(first, 0.55), try leftHalf(twin, 0.55), "The titles should differ on the front")
        XCTAssertEqual(try leftHalf(first, 1), try leftHalf(twin, 1), "The title shows through the open cover")
    }

    func testAnInterruptedBookGoesBackFromWhereItIs() {
        var clock = BookClock()
        let start = Date(timeIntervalSince1970: 0)
        clock.move(to: 1, fullDuration: 2, at: start)
        XCTAssertEqual(clock.time(at: start.addingTimeInterval(1)), 0.5, accuracy: 0.001)
        clock.move(to: 0, fullDuration: 1, at: start.addingTimeInterval(1))
        XCTAssertEqual(clock.duration, 0.5, accuracy: 0.001)
        XCTAssertEqual(clock.time(at: start.addingTimeInterval(1)), 0.5, accuracy: 0.001)
        XCTAssertEqual(clock.time(at: start.addingTimeInterval(1.5)), 0, accuracy: 0.001)
        clock.rest()
        XCTAssertEqual(clock.time(at: start), 0)
    }

    /** Counts the brass name plates down the middle: several rows of brass above each title. */
    private func plates(_ image: UIImage) throws -> Int {
        let picture = try XCTUnwrap(image.cgImage)
        let (width, height) = (393, Int(image.size.height))
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        let context = try XCTUnwrap(CGContext(data: &pixels, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.draw(picture, in: CGRect(x: 0, y: 0, width: width, height: height))
        let brass = (0..<height).map { y in
            (175..<218).filter { x in
                let at = (y * width + x) * 4
                return pixels[at] > 185 && pixels[at + 1] > 145 && Int(pixels[at + 1]) - Int(pixels[at + 2]) > 45
            }.count > 28
        }
        var count = 0, last = -100
        for y in 0..<(height - 1) where brass[y] && brass[y + 1] {
            if y - last > 40 { count += 1 }
            last = y
        }
        return count
    }

    private func scene() throws -> UIWindowScene {
        let deadline = Date().addingTimeInterval(20)
        while Date() < deadline {
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            if let active = scenes.first(where: { $0.activationState == .foregroundActive }) { return active }
            RunLoop.main.run(until: Date().addingTimeInterval(0.1))
        }
        return try XCTUnwrap(nil, "The app has no active scene")
    }

    @discardableResult
    private func draw(_ name: String, height: CGFloat = 760, @ViewBuilder _ view: () -> some View) throws -> UIImage {
        let size = CGSize(width: 393, height: height)
        // iOS draws only windows that belong to the running app's scene.
        let window = UIWindow(windowScene: try scene())
        window.frame = CGRect(origin: .zero, size: size)
        window.windowLevel = .alert
        window.rootViewController = UIHostingController(rootView: view().preferredColorScheme(.dark))
        window.makeKeyAndVisible()
        window.layoutIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.5))
        let image = UIGraphicsImageRenderer(size: size).image { _ in
            XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
        }
        window.isHidden = true
        guard let folder = ProcessInfo.processInfo.environment["ENZIGN_SCENES"] else { return image }
        try FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: folder).appendingPathComponent("\(name).png"))
        return image
    }
}
