import Foundation

/** Speech that is prepared ahead of the listener. */
@MainActor
public final class SpeechQueue {
    public enum Item: Sendable {
        case speech(NarratedSpeech)
        case foreign(ReaderPosition, language: String)
        case end
    }

    private var ready: [NarratedSpeech] = []
    private var failure: Error?
    private var last: Item?
    private var task: Task<Void, Never>?

    /** Seconds of speech that nobody has asked for yet. */
    public private(set) var reserve = 0.0

    /** - Parameter hasRoom: Whether to prepare more, given the reserve. Asked again until it agrees. */
    public init(prepare: @escaping @Sendable () async throws -> Item, hasRoom: @escaping @MainActor (Double) throws -> Bool) {
        task = Task { [weak self] in
            do {
                while !Task.isCancelled {
                    while let self, try !hasRoom(self.reserve) { try await Task.sleep(for: .milliseconds(250)) }
                    let item = try await prepare()
                    guard let self, !Task.isCancelled else { return }
                    if case .speech(let speech) = item {
                        ready.append(speech)
                        reserve += Double(speech.samples.count) / Double(kokoroSampleRate)
                    } else {
                        last = item
                        return
                    }
                }
            } catch {
                self?.failure = error
            }
        }
    }

    /** The next speech, or nil when none is ready. */
    public func next() throws -> NarratedSpeech? {
        guard !ready.isEmpty else {
            if let failure { throw failure }
            return nil
        }
        let speech = ready.removeFirst()
        reserve -= Double(speech.samples.count) / Double(kokoroSampleRate)
        return speech
    }

    /** What stands at the end, once everything before it was taken. */
    public var ending: Item? { ready.isEmpty ? last : nil }

    public func cancel() { task?.cancel() }

    public func stop() async {
        task?.cancel()
        await task?.value
    }

    /** Waits until nothing more will be prepared. */
    func finish() async { await task?.value }
}

/** The voice works ahead in bursts, so that a busy moment is never heard and the phone can rest in between. */
public struct SpeechReserve {
    private var filling = true

    public init() {}

    public mutating func hasRoom(_ seconds: Double, warm: Bool) -> Bool {
        if seconds >= 60 { filling = false }
        if seconds < 40 { filling = true }
        return warm ? seconds < 20 : filling
    }
}

/** A phone may need a moment to get ahead, and the other voice sounds much worse. But not all the time. */
public struct SpeechPatience {
    private var waited = 0
    private var spoken = 0

    public init() {}

    public mutating func spoke(_ samples: Int) { spoken += samples }

    public mutating func waited(_ samples: Int) throws {
        waited += samples
        if waited > 8 * kokoroSampleRate && waited * 4 > spoken { throw KokoroError.tooSlow }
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
