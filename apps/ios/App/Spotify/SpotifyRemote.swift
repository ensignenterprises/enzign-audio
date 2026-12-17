import EnzignCore
import Foundation
#if canImport(SpotifyiOS)
import SpotifyiOS

/** App Remote controls the installed Spotify app. No audio or artwork passes through this adapter. */
@MainActor
final class SpotifyRemote: NSObject, SPTAppRemoteDelegate {
    private let configuration: SPTConfiguration
    private let auth: SpotifyAuth
    private var connection: SPTAppRemote?
    private var request: Task<Void, Never>?
    private var pending: SpotifyItem?
    private var controlling = false
    private var generation = 0
    var willPlay: () -> Void = {}

    init(config: SpotifyConfig, auth: SpotifyAuth) {
        self.auth = auth
        configuration = SPTConfiguration(clientID: config.clientId, redirectURL: URL(string: SpotifyConfig.redirectURI)!)
        super.init()
    }

    func play(_ item: SpotifyItem) {
        cancelRequest()
        willPlay()
        guard SpotifyLinks.appInstalled else {
            SpotifyLinks.open(item)
            return
        }
        pending = item
        if let connection, connection.isConnected {
            sendPlay(connection)
            return
        }
        disconnect()
        request = Task { [weak self, auth] in
            let token = try? await auth.accessToken()
            guard let self, !Task.isCancelled else { return }
            guard let token else { fallback(); return }
            let remote = SPTAppRemote(configuration: configuration, logLevel: .none)
            connection = remote
            remote.delegate = self
            remote.connectionParameters.accessToken = token
            remote.connect()
            do { try await Task.sleep(for: .seconds(5)) } catch { return }
            if connection === remote, pending != nil { fallback() }
        }
    }

    func pause() {
        cancelRequest()
        if controlling { connection?.playerAPI?.pause(nil) }
        controlling = false
    }

    func signOut() {
        pause()
        disconnect()
    }

    private func cancelRequest() {
        generation &+= 1
        request?.cancel()
        request = nil
        pending = nil
    }

    private func disconnect() {
        controlling = false
        connection?.delegate = nil
        connection?.disconnect()
        connection = nil
    }

    private func fallback() {
        let item = pending
        cancelRequest()
        disconnect()
        if let item { SpotifyLinks.open(item) }
    }

    private func sendPlay(_ remote: SPTAppRemote) {
        guard let pending else { return }
        guard let player = remote.playerAPI else { fallback(); return }
        let attempt = generation
        controlling = true
        player.play(pending.uri) { [weak self] _, error in
            Task { @MainActor in
                guard let self, self.generation == attempt else { return }
                if error != nil { self.fallback() } else { self.cancelRequest() }
            }
        }
    }

    func appRemoteDidEstablishConnection(_ appRemote: SPTAppRemote) {
        if connection === appRemote { sendPlay(appRemote) }
    }

    func appRemote(_ appRemote: SPTAppRemote, didFailConnectionAttemptWithError error: Error?) {
        if connection === appRemote { fallback() }
    }

    func appRemote(_ appRemote: SPTAppRemote, didDisconnectWithError error: Error?) {
        if connection === appRemote { fallback() }
    }
}
#else
@MainActor
final class SpotifyRemote {
    var willPlay: () -> Void = {}
    init(config: SpotifyConfig, auth: SpotifyAuth) {}
    func play(_ item: SpotifyItem) {
        willPlay()
        SpotifyLinks.open(item)
    }
    func pause() {}
    func signOut() {}
}
#endif
