import EnzignAPI
import Foundation
import HTTPTypes
import OpenAPIRuntime

/** A response outside 2xx, with the server's RFC 9457 detail when it sent one. */
public struct ServerStatusError: Error, Equatable {
    public let status: Int
    public let detail: String?
    public let problemType: String?

    init(status: Int, detail: String?, problemType: String? = nil) {
        self.status = status
        self.detail = detail
        self.problemType = problemType
    }
}

/**
 * Turns every non-2xx response into [ServerStatusError], so callers can
 * read `.ok` and handle one error type for any refusal.
 */
public struct StatusMiddleware: ClientMiddleware {
    public init() {}

    public func intercept(
        _ request: HTTPRequest,
        body: HTTPBody?,
        baseURL: URL,
        operationID: String,
        next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        let (response, responseBody) = try await next(request, body, baseURL)
        guard response.status.kind != .successful else { return (response, responseBody) }
        var problem: Components.Schemas.Problem?
        if let responseBody, let data = try? await Data(collecting: responseBody, upTo: 64 * 1024) {
            problem = try? JSONDecoder().decode(Components.Schemas.Problem.self, from: data)
        }
        let detail = problem?.detail
        throw ServerStatusError(
            status: response.status.code, detail: detail?.isEmpty == false ? detail : nil, problemType: problem?._type
        )
    }
}

extension Error {
    /** The HTTP status the server refused with, if this error is a refusal. */
    public var serverStatus: Int? { serverStatusError?.status }

    public var serverStatusError: ServerStatusError? {
        if let error = self as? ServerStatusError { return error }
        if let error = self as? ClientError { return error.underlyingError.serverStatusError }
        return nil
    }

    /** Whether the request never reached the server or its answer was lost. */
    public var isConnectionFailure: Bool { serverStatusError == nil && !(self is CancellationError) }
}

/** The API client for a paired server, sending through [transport]. */
public func makeClient(_ transport: any ClientTransport, serverURL: URL = PairedOrigin.apiBase) -> Client {
    Client(
        serverURL: serverURL,
        configuration: Configuration(dateTranscoder: ServerDates()),
        transport: transport,
        middlewares: [StatusMiddleware()]
    )
}

/** RFC 3339 dates as the Go server writes them: with or without fractional seconds. */
public struct ServerDates: DateTranscoder {
    public init() {}

    public func encode(_ date: Date) throws -> String {
        Self.fractional().string(from: date)
    }

    public func decode(_ text: String) throws -> Date {
        // Go writes up to nine fractional digits; the formatter reads milliseconds.
        var normalized = text
        if let dot = text.firstIndex(of: "."),
           let end = text[text.index(after: dot)...].firstIndex(where: { !$0.isASCII || !$0.isNumber }) {
            let digits = text[text.index(after: dot)..<end]
            normalized = text[..<dot] + "." + (digits + "000").prefix(3) + text[end...]
        }
        if let date = Self.fractional().date(from: normalized) ?? Self.whole().date(from: text) { return date }
        throw DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "Invalid date \(text)"))
    }

    // ISO8601DateFormatter isn't Sendable, so make one per call; dates are few per response.
    private static func fractional() -> ISO8601DateFormatter {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }

    private static func whole() -> ISO8601DateFormatter {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter
    }
}
