import EnzignCore
import Foundation
import Observation
import UIKit

/** Everything the app holds across screens: the pairing, the paired session and playback. */
@MainActor
@Observable
final class AppModel {
    let pairing: PairingModel
    let playback: PlaybackModel
    let narrator = ReaderNarrator()
    var readerPageVisible = false
    var showReadingPlayer = false
    /** Streaming services this build has keys for (ADR 0017); nil hides them. */
    let spotify = SpotifyModel.fromBundle()
    let appleMusic: AppleMusicModel?
    private(set) var session: LibrarySession?
    private(set) var pairingError: String?
    private let monitor = NetworkMonitor()
    private let defaults = DefaultsStore()

    init() {
        let playback = PlaybackModel()
        let appleMusic = AppleMusicModel.fromBundle()
        self.playback = playback
        self.appleMusic = appleMusic
        let networking = AppNetworking()
        let quality = AwayQuality { UserDefaults.standard.bool(forKey: AwayQuality.originalKey) }
        let caches = ServerCaches(root: .cachesDirectory.appending(path: "servers", directoryHint: .isDirectory))
        pairing = PairingModel(
            credentials: KeychainCredentialStore(), settings: defaults, redeemer: Redeemer(networking: networking),
            adminAuthentication: DeviceAuthentication(),
            engine: OnDeviceEngine(),
            downloads: Self.downloadPlace,
            caches: caches,
            beforeDisconnect: { [weak playback, weak appleMusic] in
                playback?.attach(nil, positions: nil, cleanVoices: nil)
                appleMusic?.pauseForOtherPlayback()
            }
        ) { record, id, revoked in
            DeviceConnection(
                record: record, pairingID: id, networking: networking, place: Self.downloadPlace, caches: caches,
                quality: quality, unauthorized: revoked
            )
        }
        Task.detached(priority: .utility) { [defaults] in defaults.migrateActivity() }
        pairing.restore()
        // Only one player is audible: each pauses the other as it starts.
        let narrator = self.narrator
        let remote = spotify?.remote
        playback.attachNarrator(narrator)
        narrator.willPlay = { [weak playback, weak appleMusic, weak remote] in
            playback?.pause()
            remote?.pause()
            appleMusic?.pauseForOtherPlayback()
        }
        remote?.willPlay = { [weak playback, weak appleMusic, weak narrator] in
            narrator?.yieldControls()
            if playback?.isPlaying == true { playback?.pause() }
            appleMusic?.pauseForOtherPlayback()
        }
        playback.willPlay = { [weak appleMusic, weak narrator, weak remote] in
            remote?.pause()
            narrator?.yieldControls()
            appleMusic?.pauseForOtherPlayback()
        }
        if let appleMusic {
            appleMusic.pauseOtherPlayback = { [weak playback, weak narrator, weak remote] in
                remote?.pause()
                narrator?.yieldControls()
                if playback?.isPlaying == true { playback?.pause() }
            }
        }
        playback.heard = { [weak self] entry in self?.session?.played(entry) }
        monitor.start { [weak self] in
            self?.pairing.networkChanged()
            self?.playback.flushPositions()
            if let session = self?.session { Task { await session.sendPlays() } }
            self?.session?.downloads?.networkChanged()
        }
        sync()
    }

    /** Builds the session for the approved connection, or drops it when there is none. */
    func sync() {
        let connection = pairing.connection
        if session?.connection !== connection {
            showReadingPlayer = false
            narrator.stopShared()
            session?.uploads.close()
            session?.downloads?.close()
            session = connection.map { connection in
                LibrarySession(
                    connection: connection, defaults: defaults, imports: connection.onDevice ? FileImportStore() : nil
                ) { [monitor] in monitor.metered }
            }
            playback.attach(
                connection, positions: connection.map { PositionLog(store: defaults, pairingKey: $0.storageKey) },
                cleanVoices: connection.map { CleanVoices(store: defaults, pairingKey: $0.storageKey) },
                artwork: session?.artwork
            )
        }
    }

    @discardableResult
    func pair(_ text: String) async -> Bool {
        pairingError = nil
        do {
            try await pairing.pair(text, deviceName: Self.deviceName)
            sync()
            return true
        } catch {
            pairingError = Self.message(for: error)
            return false
        }
    }

    /** Opens the library inside this app, which needs no server. */
    @discardableResult
    func openOnDevice() async -> Bool {
        pairingError = nil
        do {
            try await pairing.openOnDevice()
            sync()
            return true
        } catch {
            pairingError = Self.message(for: error)
            return false
        }
    }

    func clearPairingError() {
        pairingError = nil
    }

    /** Kept until removed here, but left out of backups: the server has it all. */
    private static let downloadPlace: DownloadPlace = {
        var folder = URL.applicationSupportDirectory.appending(path: "Downloads", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        return DownloadPlace(root: folder)
    }()

    private static var deviceName: String {
        let name = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return String((name.isEmpty ? UIDevice.current.model : name).prefix(64))
    }

    static func message(for failure: PairingFailure) -> String {
        switch failure {
        case .invalidCode: "That isn’t an Enzign Archive pairing code."
        case .certificate: "The server’s certificate doesn’t match. Scan a new code."
        case let .rejected(detail): detail ?? "The server refused this code. Ask for a new one."
        case .unavailable: "Couldn’t reach the server. Try again."
        case .storage: "Couldn’t access the pairing on this device. Try again."
        case .limit: "This device can save up to 8 profiles. Remove one before adding another."
        case .busy: "Wait for the current pairing action to finish."
        case .screenLockRequired: "Set a device passcode to switch to this admin profile."
        case .authenticationFailed: "Couldn’t unlock this profile. Try again."
        case .cancelled: ""
        case .onDevice: "Couldn’t open the library on this device. Try again."
        }
    }
}
