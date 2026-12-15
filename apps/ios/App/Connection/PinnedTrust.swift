import CryptoKit
import EnzignCore
import Foundation
import Security

/**
 * The URLSession delegate for a pinned home server: accepts the server's
 * certificate only when its key matches the pin, it is in date and names the
 * server's IP address. It refuses redirects and client-certificate requests.
 * Without a server it is the delegate for the tunnel's loopback bridge,
 * which only refuses redirects.
 */
final class PinnedTrust: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let server: PinnedServer?

    init(server: PinnedServer?) {
        self.server = server
    }

    func urlSession(
        _: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let (disposition, credential) = evaluate(challenge)
        completionHandler(disposition, credential)
    }

    func urlSession(
        _: URLSession,
        task _: URLSessionTask,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let (disposition, credential) = evaluate(challenge)
        completionHandler(disposition, credential)
    }

    func urlSession(
        _: URLSession,
        task _: URLSessionTask,
        willPerformHTTPRedirection _: HTTPURLResponse,
        newRequest _: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    private func evaluate(_ challenge: URLAuthenticationChallenge) -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        let space = challenge.protectionSpace
        guard let server,
              space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = space.serverTrust,
              Self.bare(space.host) == server.host, space.port == server.port,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let leaf = chain.first
        else { return (.cancelAuthenticationChallenge, nil) }
        do {
            let certificate = try ServerCertificate(der: SecCertificateCopyData(leaf) as Data)
            try certificate.check(against: server, now: Date()) { Array(SHA256.hash(data: $0)) }
            return (.useCredential, URLCredential(trust: trust))
        } catch {
            return (.cancelAuthenticationChallenge, nil)
        }
    }

    private static func bare(_ host: String) -> String {
        host.hasPrefix("[") && host.hasSuffix("]") ? String(host.dropFirst().dropLast()) : host
    }
}

extension URLSessionConfiguration {
    /** Ephemeral: never a proxy, cookies or a cache. */
    static func enzign(timeout: TimeInterval) -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.connectionProxyDictionary = [:]
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = timeout
        configuration.waitsForConnectivity = false
        return configuration
    }
}

extension URLSession {
    /** A session pinned to [server], or for the loopback bridge when it is nil. */
    static func enzign(server: PinnedServer?, timeout: TimeInterval) -> URLSession {
        URLSession(configuration: .enzign(timeout: timeout), delegate: PinnedTrust(server: server), delegateQueue: nil)
    }
}
