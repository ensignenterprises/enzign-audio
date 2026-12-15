import Foundation

/** How a request reaches the paired server. */
public enum Route: Sendable, Equatable {
    case home
    case away
}

/**
 * Chooses between the home LAN and the tailcat tunnel (ADR 0015): home first,
 * away when home doesn't answer. While away it rechecks home in the
 * background at most every [recheckInterval], and a network change or a
 * failed tunnel forgets the choice, so the next request tries home again.
 */
public final class RouteSelector: @unchecked Sendable {
    private let hasHome: Bool
    private let hasAway: Bool
    private let probeHome: @Sendable () async -> Bool
    private let now: @Sendable () -> Date
    private let recheckInterval: TimeInterval
    private let lock = NSLock()

    private var current: Route?
    private var homeCheckedAt = Date.distantPast
    private var generation = 0 // bumped when a choice is forgotten
    private var rechecking = false
    private var choosing: Task<Route, Never>?

    public init(
        hasHome: Bool,
        hasAway: Bool,
        probeHome: @escaping @Sendable () async -> Bool,
        now: @escaping @Sendable () -> Date = Date.init,
        recheckInterval: TimeInterval = 60
    ) {
        precondition(hasHome || hasAway)
        self.hasHome = hasHome
        self.hasAway = hasAway
        self.probeHome = probeHome
        self.now = now
        self.recheckInterval = recheckInterval
    }

    public func select() async -> Route {
        if !hasAway { return .home }
        if !hasHome { return .away }
        let pick: Result<Route, Never>? = lock.withLock {
            guard let current else { return nil }
            if current == .away { recheckHomeLater() }
            return .success(current)
        }
        if case let .success(route) = pick { return route }
        let pending: Task<Route, Never> = lock.withLock {
            if let current { return Task { current } }
            if let choosing { return choosing }
            let started = generation
            let task = Task { [probeHome] in await probeHome() ? Route.home : Route.away }
            choosing = task
            Task { await self.finishChoosing(task, generation: started) }
            return task
        }
        return await pending.value
    }

    private func finishChoosing(_ task: Task<Route, Never>, generation started: Int) async {
        let route = await task.value
        lock.withLock {
            if choosing == task { choosing = nil }
            if generation == started, current == nil {
                current = route
                homeCheckedAt = now()
            }
        }
    }

    /** Reports that [route] failed a request, so the next one may choose again. */
    public func failed(_ route: Route) {
        lock.withLock {
            guard current == route else { return }
            generation += 1
            if route == .home, hasAway {
                current = .away
                homeCheckedAt = now()
            } else {
                current = nil
            }
        }
    }

    /** The device changed networks: the next request tries home first. */
    public func networkChanged() {
        lock.withLock {
            generation += 1
            current = nil
            choosing = nil
        }
    }

    /** Called with the lock held. */
    private func recheckHomeLater() {
        guard !rechecking, now().timeIntervalSince(homeCheckedAt) >= recheckInterval else { return }
        rechecking = true
        homeCheckedAt = now()
        let started = generation
        Task { [probeHome] in
            let home = await probeHome()
            self.lock.withLock {
                self.rechecking = false
                if home, self.generation == started, self.current == .away { self.current = .home }
            }
        }
    }

    /** The route currently chosen, if any; for tests and diagnostics. */
    public var chosen: Route? { lock.withLock { current } }
}
