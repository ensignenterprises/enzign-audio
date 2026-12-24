import EnzignAPI
import Foundation
import Observation

public typealias ServerUpdate = Components.Schemas.ServerUpdate

/** Asks an admin's server about new versions, and to install them (ADR 0027). */
@MainActor
@Observable
public final class ServerUpdates {
    public private(set) var update: ServerUpdate?
    /** False for a server from before updates, or a profile that may not see them. */
    public private(set) var supported = true
    /** False while the server is away, as during its restart. */
    public private(set) var answering = true

    private let client: Client
    private let busyWait: Duration
    @ObservationIgnored private var nap: Task<Void, Never>?
    @ObservationIgnored private var request = 0

    public init(client: Client, busyWait: Duration = .seconds(2)) {
        self.client = client
        self.busyWait = busyWait
    }

    public var installing: Bool { update?.state == .installing }
    public var busy: Bool { installing || update?.state == .checking }

    /** The version that can be installed now. */
    public var offer: String? { update?.state == .available ? update?.version : nil }

    /** Whether the offered version was tried and didn't work. */
    public var offerFailed: Bool {
        offer != nil && update?.last?.version == offer && update?.last?.outcome == "rolled-back"
    }

    /** Keeps this current until the task is cancelled. */
    public func follow() async {
        while !Task.isCancelled {
            await ask { try await $0.getServerUpdate().ok.body.json }
            let wait: Duration = busy || !answering ? busyWait : .seconds(3600)
            let nap = Task { _ = try? await Task.sleep(for: wait) }
            self.nap = nap
            await withTaskCancellationHandler { await nap.value } onCancel: { nap.cancel() }
        }
    }

    public func check() async {
        await ask { try await $0.checkServerUpdate().accepted.body.json }
        nap?.cancel()
    }

    /** Starts installing the version on offer. [follow] then tells how it goes. */
    public func install() async {
        guard let version = offer else { return }
        await ask { try await $0.installServerUpdate(body: .json(.init(version: version))).accepted.body.json }
        nap?.cancel()
    }

    private func ask(_ send: (Client) async throws -> ServerUpdate) async {
        request += 1
        let current = request
        let result: Result<ServerUpdate, any Error>
        do { result = .success(try await send(client)) } catch { result = .failure(error) }
        // An answer to an older question says nothing new, and a cancelled one nothing at all.
        guard current == request, !Task.isCancelled else { return }
        switch result {
        case let .success(answer):
            (update, supported, answering) = (answer, true, true)
        case let .failure(error):
            switch error.serverStatus {
            case 403, 404: (update, supported, answering) = (nil, false, true)
            default: answering = false
            }
        }
    }
}
