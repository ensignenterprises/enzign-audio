import Foundation
import HTTPTypes
import OpenAPIRuntime

/**
 * Shows downloaded albums, stories and playlists when the server can't be
 * reached or no longer has them: their details and covers come from this
 * device then. Pages above don't know the difference.
 */
struct SavedAnswers: ClientTransport {
    let server: any ClientTransport
    let folder: DownloadFolder

    func send(
        _ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String
    ) async throws -> (HTTPResponse, HTTPBody?) {
        let path = String((request.path ?? "").prefix { $0 != "?" })
        guard request.method == .get, folder.hasAnswer(path) else {
            return try await server.send(request, body: body, baseURL: baseURL, operationID: operationID)
        }
        do {
            let answer = try await server.send(request, body: body, baseURL: baseURL, operationID: operationID)
            // The tunnel can't reach the server, or the server moved or lost what is still kept here.
            if ![502, 504, 404].contains(answer.0.status.code) { return answer }
        } catch {
            if Task.isCancelled || error is CancellationError { throw error }
        }
        guard let data = folder.answer(path) else { throw URLError(.cannotConnectToHost) }
        var response = HTTPResponse(status: .ok)
        response.headerFields[.contentType] = path.hasPrefix("/library/covers/") ? "image/jpeg" : "application/json"
        return (response, HTTPBody(data))
    }
}
