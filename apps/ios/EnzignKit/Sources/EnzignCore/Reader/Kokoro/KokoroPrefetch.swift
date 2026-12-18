import Foundation

@MainActor
public final class KokoroPrefetch<Value: Sendable> {
    @MainActor
    private final class Completion {
        var ready = false
    }

    private let completion: Completion
    private let task: Task<Value, Error>

    public var isReady: Bool { completion.ready }

    public init(load: @escaping @Sendable () async throws -> Value) {
        let completion = Completion()
        self.completion = completion
        self.task = Task {
            defer { completion.ready = true }
            return try await load()
        }
    }

    public func value() async throws -> Value {
        try await withTaskCancellationHandler {
            try await task.value
        } onCancel: { [task] in
            task.cancel()
        }
    }

    public func cancel() { task.cancel() }
}

public struct KokoroUnderruns {
    private var consecutive = 0

    public init() {}

    public mutating func finishedPlayback(nextChunkReady: Bool) throws {
        consecutive = nextChunkReady ? 0 : consecutive + 1
        if consecutive >= 2 { throw KokoroError.tooSlow }
    }
}

public enum KokoroAvailability {
    case ready, retryOnNewSelection, invalidModel

    public mutating func resetTransientFailure() {
        if self == .retryOnNewSelection { self = .ready }
    }

    public mutating func recordFailure(_ error: Error) {
        self = (error as? KokoroError) == .invalidModel ? .invalidModel : .retryOnNewSelection
    }
}
