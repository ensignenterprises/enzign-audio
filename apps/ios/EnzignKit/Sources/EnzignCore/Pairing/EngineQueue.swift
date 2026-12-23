import Foundation

/**
 * Runs the on-device engine's work in order and off the main actor. Closing
 * waits for a running scan, and deleting removes every file. Opening waits
 * for both, so neither can hit a library opened after it.
 */
@MainActor
final class EngineQueue {
    private let engine: LocalEngine
    private var last: Task<Void, Never>?

    init(_ engine: LocalEngine) { self.engine = engine }

    func open() async throws(PairingFailure) -> PairingRecord {
        let result = await run { engine in Result { try PairingRecord(lan: engine.open(), onDevice: true) } }.value
        guard case let .success(record) = result else { throw .onDevice }
        return record
    }

    func close() { _ = run { $0.close() } }

    func sweep() { _ = run { $0.sweep() } }

    func resume() async -> Bool { await run { $0.resume() }.value }

    func delete() async -> Bool { await run { (try? $0.deleteLibrary()) != nil }.value }

    func idle() async { await last?.value }

    private func run<Output: Sendable>(_ work: @escaping @Sendable (LocalEngine) -> Output) -> Task<Output, Never> {
        let engine = engine, earlier = last
        let task = Task.detached {
            await earlier?.value
            return work(engine)
        }
        last = Task { _ = await task.value }
        return task
    }
}
