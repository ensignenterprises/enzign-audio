import EnzignAPI
import Foundation

extension DeviceConnection {
    /**
     * Shows what this device kept from the last visit at once, and then what
     * the server has now if that is different. Throws with nothing to show, and
     * when what it showed is gone from the server.
     */
    @MainActor
    public func savedFirst<Value: Equatable & Sendable>(
        _ load: @MainActor (Client) async throws -> Value, show: @MainActor (Value) -> Void
    ) async throws {
        var saved: Value?
        if let savedClient { saved = try? await load(savedClient) }
        if let saved { show(saved) }
        do {
            let current = try await load(client)
            if current != saved { show(current) }
        } catch {
            if saved == nil || Task.isCancelled || error is CancellationError || error.serverStatus == 404 { throw error }
        }
    }
}

/** The result of [work], or nil if it fails or takes longer than [limit]. */
public func within<Value: Sendable>(_ limit: Duration, _ work: @escaping @Sendable () async throws -> Value) async -> Value? {
    await withTaskGroup(of: Value?.self) { group in
        group.addTask { try? await work() }
        group.addTask {
            try? await Task.sleep(for: limit)
            return nil
        }
        defer { group.cancelAll() }
        return await group.next() ?? nil
    }
}
