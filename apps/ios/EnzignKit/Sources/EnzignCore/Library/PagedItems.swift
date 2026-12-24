import Foundation
import Observation

/**
 * A list that loads a page at a time. The load belongs to the list, not to the
 * row that asked for it: what a load shows pushes that row off the screen, and
 * if it ended with the row, the new items would go away, the row would come
 * back, and it would all start over.
 */
@MainActor
@Observable
public final class PagedItems<Item: Sendable> {
    /** Loads the page at an offset. It can show one twice: as it was at the last visit, and as it is. */
    public typealias Fetch = @MainActor (_ offset: Int, _ show: @MainActor (Page<Item>) -> Void) async throws -> Void

    public private(set) var items: [Item] = []
    public private(set) var loading = false
    public private(set) var failed = false
    /** Where the next page starts, or nil at the end. It changes only once a page is final, because views load by it. */
    public private(set) var next: Int? = 0

    @ObservationIgnored private var final: [Item] = []
    @ObservationIgnored private var running: Task<Void, Never>?
    @ObservationIgnored private var interrupted = false
    private let joined: ([Item], [Item]) -> [Item]
    private let fetch: Fetch

    /** [joined] adds a page to the items before it. */
    public init(joined: @escaping ([Item], [Item]) -> [Item] = { $0 + $1 }, fetch: @escaping Fetch) {
        self.joined = joined
        self.fetch = fetch
    }

    /** Loads the next page, or waits for the one that is loading. */
    public func loadMore() async {
        if running == nil, let offset = next {
            loading = true
            interrupted = false
            running = Task { await load(offset) }
        }
        await running?.value
    }

    /** Starts over. A load that is still running no longer counts. */
    public func reload() async {
        stop()
        items = []
        final = []
        failed = false
        next = 0
        await loadMore()
    }

    /** Goes on with a load that [stop] cut off, because the row that asks for pages may be off the screen. */
    public func resume() async {
        if interrupted { await loadMore() }
    }

    /** Ends a load that nobody needs now. What it showed stays until the next one. */
    public func stop() {
        interrupted = interrupted || running != nil
        running?.cancel()
        running = nil
        loading = false
    }

    private func load(_ offset: Int) async {
        var last: Page<Item>?
        var problem: Error?
        do {
            try await fetch(offset) { page in
                guard !Task.isCancelled else { return }
                items = joined(final, page.items)
                last = page
            }
        } catch {
            problem = error
        }
        // Only stop() cancels this, and whatever came after that is in charge.
        guard !Task.isCancelled else { return }
        running = nil
        loading = false
        failed = problem != nil
        if let last, !failed {
            final = items
            next = last.next
        } else {
            items = final
        }
    }
}
