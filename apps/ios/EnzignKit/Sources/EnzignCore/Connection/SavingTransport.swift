import Foundation
import HTTPTypes
import OpenAPIRuntime

/**
 * Keeps the pictures and lists that the server lets this device keep, so they
 * show at once and are downloaded again only after a change. Requests don't
 * name a route here, so an answer from home also counts away. Without a
 * connection an old answer is better than none.
 */
struct SavingTransport: ClientTransport {
    private static let longestAnswer = 4 << 20

    let next: any ClientTransport
    let answers: AnswerStore
    var change: ChangeMark?
    /** Answers only from this device, and fails at once for anything else. */
    var onlySaved = false
    var now: @Sendable () -> Date = Date.init

    func send(
        _ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String
    ) async throws -> (HTTPResponse, HTTPBody?) {
        guard request.method == .get, let path = request.path,
              request.headerFields[.range] == nil, request.headerFields[.ifNoneMatch] == nil
        else {
            if onlySaved { throw URLError(.resourceUnavailable) }
            return try await next.send(request, body: body, baseURL: baseURL, operationID: operationID)
        }
        let saved = answers.read(path)
        if onlySaved {
            guard let saved, showable(saved) else { throw URLError(.resourceUnavailable) }
            return Self.answer(saved)
        }
        if let saved, saved.isFresh(now()) { return Self.answer(saved) }
        var asked = request
        if let saved, !saved.tag.isEmpty { asked.headerFields[.ifNoneMatch] = saved.tag }
        let response: HTTPResponse
        let received: HTTPBody?
        do {
            (response, received) = try await next.send(asked, body: nil, baseURL: baseURL, operationID: operationID)
        } catch {
            guard let saved, showable(saved), !Task.isCancelled, !(error is CancellationError) else { throw error }
            return Self.answer(saved)
        }
        switch response.status.code {
        case 200:
            return try await keep(path, response, received)
        case 304:
            guard var saved else { return (response, received) }
            saved.checkedAt = now()
            answers.store(saved)
            return Self.answer(saved)
        case 502, 504:
            // The tunnel to the server is down.
            guard let saved, showable(saved) else { return (response, received) }
            return Self.answer(saved)
        default:
            if response.status.code == 404 { answers.delete(path) }
            return (response, received)
        }
    }

    private func keep(_ path: String, _ response: HTTPResponse, _ body: HTTPBody?) async throws -> (HTTPResponse, HTTPBody?) {
        guard let body, let fresh = Self.freshness(response) else { return (response, body) }
        // The app's transports hold the whole answer already. Compressed ones have no known length.
        let data = try await Data(collecting: body, upTo: .max)
        guard data.count <= Self.longestAnswer else { return (response, HTTPBody(data)) }
        answers.store(SavedAnswer(
            path: path, tag: response.headerFields[.eTag] ?? "", type: response.headerFields[.contentType] ?? "",
            checkedAt: now(), fresh: fresh, body: data
        ))
        return (response, HTTPBody(data))
    }

    private func showable(_ saved: SavedAnswer) -> Bool { change?.allows(saved) ?? true }

    /** For how many seconds an answer is good without asking again, or nil if it must not be kept. */
    static func freshness(_ response: HTTPResponse) -> TimeInterval? {
        let type = response.headerFields[.contentType] ?? ""
        let picture = type.hasPrefix("image/")
        guard picture || type.hasPrefix("application/json") else { return nil }
        guard let caching = response.headerFields[.cacheControl]?.lowercased() else {
            // Through the tunnel, a server from before cover tags says nothing about them.
            return picture ? 24 * 60 * 60 : nil
        }
        let rules = caching.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
        guard !rules.contains("no-store"), response.headerFields[.eTag] != nil else { return nil }
        if rules.contains("no-cache") { return 0 }
        return rules.first { $0.hasPrefix("max-age=") }.flatMap { TimeInterval($0.dropFirst(8)) } ?? 0
    }

    private static func answer(_ saved: SavedAnswer) -> (HTTPResponse, HTTPBody?) {
        var response = HTTPResponse(status: .ok)
        response.headerFields[.contentType] = saved.type
        return (response, HTTPBody(saved.body))
    }
}
