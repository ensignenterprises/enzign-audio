import EnzignCore
import Foundation
import Observation
import UIKit

/** Everything the app holds across screens: the pairing, the paired session and playback. */
@MainActor
@Observable
final class AppModel {
    let pairing: PairingModel
    let playback = PlaybackModel()
    /** Streaming services this build has keys for (ADR 0017); nil hides them. */
    let spotify = SpotifyModel.fromBundle()
    let appleMusic = AppleMusicModel.fromBundle()
    private(set) var session: LibrarySession?
    private(set) var pairingError: String?
    private let monitor = NetworkMonitor()
    private let defaults = DefaultsStore()

    init() {
        let networking = AppNetworking()
        pairing = PairingModel(store: KeychainCredentialStore(), redeemer: Redeemer(networking: networking)) { record, revoked in
            DeviceConnection(record: record, networking: networking, unauthorized: revoked)
        }
        pairing.restore()
        // Only one player is audible: each pauses the other as it starts.
        if let appleMusic {
            playback.willPlay = { [weak appleMusic] in appleMusic?.pauseForOtherPlayback() }
            appleMusic.pauseOtherPlayback = { [weak playback] in
                if playback?.isPlaying == true { playback?.pause() }
            }
        }
        monitor.start { [weak self] in self?.pairing.networkChanged() }
        sync()
    }

    /** Builds the session for the approved connection, or drops it when there is none. */
    func sync() {
        let connection = pairing.connection
        if session?.connection !== connection {
            session = connection.map { LibrarySession(connection: $0, defaults: defaults) }
            playback.attach(connection, positions: connection.map { PositionLog(store: defaults, pairingKey: $0.storageKey) })
        }
    }

    func pair(_ text: String) async {
        pairingError = nil
        do {
            try await pairing.pair(text, deviceName: Self.deviceName)
        } catch let failure as PairingFailure {
            pairingError = Self.message(for: failure)
        } catch {
            pairingError = Self.message(for: .unavailable)
        }
        sync()
    }

    func clearPairingError() {
        pairingError = nil
    }

    func forget() {
        do {
            playback.stop()
            try pairing.forget()
        } catch {
            pairingError = "Couldn’t remove the pairing from this device. Try again."
        }
        sync()
    }

    /** A pairing link opened from another app, such as a shared invite. */
    func open(_ url: URL) {
        guard url.scheme == "enzign-audio", pairing.connection == nil else { return }
        Task { await pair(url.absoluteString) }
    }

    private static var deviceName: String {
        let name = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return String((name.isEmpty ? UIDevice.current.model : name).prefix(64))
    }

    static func message(for failure: PairingFailure) -> String {
        switch failure {
        case .invalidCode: "That isn’t an Enzign Archive pairing code."
        case .certificate: "This server’s security certificate doesn’t match the code. Scan a new code from your server."
        case let .rejected(detail): detail ?? "The server refused this code. Create a new one and try again."
        case .unavailable: "Couldn’t reach the server. Check that your phone and the server are online, then try again."
        case .storage: "Couldn’t save the pairing on this device. Try again."
        }
    }
}
