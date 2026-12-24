@testable import EnzignCore
import XCTest

@MainActor
final class PagedItemsTests: XCTestCase {
    /** Shows a page kept from the last visit, and then waits for the server until [open]. */
    @MainActor
    private final class Source {
        var fresh = ["new 1", "new 2"]
        var loads: [Int] = []
        var cancelled = 0
        var open = false
        var problem: Error?

        func fetch(_ offset: Int, _ show: @MainActor (Page<String>) -> Void) async throws {
            loads.append(offset)
            show(Page(items: ["kept \(offset)"], next: nil))
            while !open {
                do { try await Task.sleep(for: .milliseconds(1)) } catch {
                    cancelled += 1
                    throw error
                }
            }
            if let problem { throw problem }
            show(Page(items: fresh, next: offset == 0 ? 2 : nil))
        }
    }

    private func wait(until done: () -> Bool) async throws {
        for _ in 0..<2000 where !done() { try await Task.sleep(for: .milliseconds(1)) }
        XCTAssertTrue(done())
    }

    /** Like the home page: a loading row is there, and asks, only while the list is empty. */
    func testCoversDoNotFlashWhileTheServerIsSlow() async throws {
        let source = Source()
        let list = PagedItems(fetch: source.fetch)
        var row: Task<Void, Never>?
        var appeared = 0
        for _ in 0..<200 {
            if list.items.isEmpty, row == nil {
                appeared += 1
                row = Task { await list.loadMore() }
            } else if !list.items.isEmpty, let gone = row {
                gone.cancel()
                row = nil
            }
            try await Task.sleep(for: .milliseconds(1))
        }
        XCTAssertEqual(appeared, 1, "the row came back, so the covers flashed")
        XCTAssertEqual(source.loads, [0])
        XCTAssertEqual(list.items, ["kept 0"])

        source.open = true
        try await wait { !list.loading }
        XCTAssertEqual(list.items, ["new 1", "new 2"])
        XCTAssertEqual(list.next, 2)
        XCTAssertEqual(source.cancelled, 0)
    }

    func testAddsPagesAndLoadsEachOnce() async {
        let source = Source()
        source.open = true
        let list = PagedItems(fetch: source.fetch)
        async let one: Void = list.loadMore()
        async let two: Void = list.loadMore()
        _ = await (one, two)
        XCTAssertEqual(source.loads, [0])
        await list.loadMore()
        XCTAssertEqual(list.items, ["new 1", "new 2", "new 1", "new 2"])
        XCTAssertNil(list.next)
        await list.loadMore()
        XCTAssertEqual(source.loads, [0, 2])
    }

    func testAStoppedLoadKeepsWhatItShowedUntilTheNextOne() async throws {
        let source = Source()
        let list = PagedItems(fetch: source.fetch)
        let first = Task { await list.loadMore() }
        try await wait { !list.items.isEmpty }
        list.stop()
        await first.value
        XCTAssertEqual(source.cancelled, 1)
        XCTAssertEqual(list.items, ["kept 0"])
        XCTAssertFalse(list.failed)
        source.open = true
        await list.loadMore()
        XCTAssertEqual(list.items, ["new 1", "new 2"])
    }

    func testComingBackGoesOnOnlyWithALoadThatWasCutOff() async throws {
        let source = Source()
        let list = PagedItems(fetch: source.fetch)
        let first = Task { await list.loadMore() }
        try await wait { !list.items.isEmpty }
        list.stop()
        await first.value
        source.open = true
        await list.resume()
        XCTAssertEqual(list.items, ["new 1", "new 2"])
        XCTAssertEqual(source.loads, [0, 0])
        // Leaving and coming back again doesn't load the next page early.
        list.stop()
        await list.resume()
        XCTAssertEqual(source.loads, [0, 0])
    }

    func testStartingOverIgnoresTheOldLoad() async throws {
        let source = Source()
        let list = PagedItems(fetch: source.fetch)
        let first = Task { await list.loadMore() }
        try await wait { !list.items.isEmpty }
        source.open = true
        source.fresh = ["other"]
        await list.reload()
        await first.value
        XCTAssertEqual(list.items, ["other"])
        XCTAssertEqual(list.next, 2)
        XCTAssertFalse(list.loading)
    }

    func testAFailureLeavesTheEarlierPages() async {
        let source = Source()
        source.open = true
        let list = PagedItems(fetch: source.fetch)
        await list.loadMore()
        source.problem = NetworkDown()
        await list.loadMore()
        XCTAssertTrue(list.failed)
        XCTAssertEqual(list.items, ["new 1", "new 2"])
        XCTAssertEqual(list.next, 2)
        source.problem = nil
        await list.loadMore()
        XCTAssertFalse(list.failed)
        XCTAssertEqual(list.items.count, 4)
    }
}
