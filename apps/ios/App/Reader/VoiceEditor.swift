import AVFoundation
import EnzignCore
import Observation

@MainActor
@Observable
final class VoiceEditor {
    enum Activity: String {
        case permission = "Requesting microphone access"
        case recording = "Recording"
        case decoding = "Reading recording"
        case matching = "Creating your voice"
        case listening = "Playing recording"
        case previewing = "Playing preview"
    }

    var name = ""
    /** The person said they may use this voice. Every new recording asks again. */
    var allowed = false
    var notice: String?
    private(set) var clip: VoiceClip?
    private(set) var activity: Activity?
    private(set) var elapsed = 0
    @ObservationIgnored private var pack: Data?
    @ObservationIgnored private var operation: Task<Void, Never>?
    @ObservationIgnored private var recorder: AVAudioRecorder?
    @ObservationIgnored private var engine: AVAudioEngine?
    @ObservationIgnored private var ownsAudio = false
    @ObservationIgnored private var generation = 0
    private let narrator: ReaderNarrator

    init(_ narrator: ReaderNarrator) { self.narrator = narrator }

    func attach() {
        narrator.interruptVoiceSetup = { [weak self] in self?.interrupt() }
    }

    func close() {
        narrator.interruptVoiceSetup = nil
        cancel()
        clip = nil
        pack = nil
    }

    private func begin(_ next: Activity, _ action: @escaping @MainActor () async throws -> Void) {
        guard activity == nil else { return }
        notice = nil
        activity = next
        operation = Task {
            do {
                try Task.checkCancellation()
                try await action()
            } catch {
                guard !Task.isCancelled else { return }
                notice = (error as? VoiceError)?.errorDescription ??
                    (activity == .decoding ? VoiceError.unreadable.errorDescription : VoiceError.unavailable.errorDescription)
                cancel()
            }
        }
    }

    func record() {
        begin(.permission) { [self] in
            let allowed = await AVAudioApplication.requestRecordPermission()
            try Task.checkCancellation()
            guard allowed else { throw VoiceError.permission }
            narrator.pause()
            narrator.willPlay()
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement)
            ownsAudio = true
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: CustomVoices.newRecording(), settings: [
                AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 16_000.0,
                AVNumberOfChannelsKey: 1, AVLinearPCMBitDepthKey: 16
            ])
            self.recorder = recorder
            guard recorder.record(forDuration: Double(VoiceClip.limit)) else { throw VoiceError.record }
            activity = .recording
            elapsed = 0
            while recorder.isRecording {
                elapsed = Int(recorder.currentTime)
                try await Task.sleep(for: .milliseconds(100))
            }
            try Task.checkCancellation()
            try await finishRecording(recorder)
        }
    }

    func stop() {
        if let recorder, activity == .recording {
            recorder.stop() // The recording task will decode the closed file.
        } else {
            cancel()
        }
    }

    private func finishRecording(_ recorder: AVAudioRecorder) async throws {
        endAudio()
        activity = .decoding
        defer {
            try? FileManager.default.removeItem(at: recorder.url)
            if self.recorder === recorder { self.recorder = nil }
        }
        try await load(recorder.url)
    }

    func open(_ url: URL) { begin(.decoding) { [self] in try await load(url) } }

    private func load(_ url: URL) async throws {
        let decoded = try await VoiceClip.decode(url)
        try Task.checkCancellation()
        clip = decoded
        pack = nil
        allowed = false
        if decoded.shortened { notice = "Using the first 30 seconds." }
        activity = nil
    }

    func listen() {
        guard let clip else { return }
        begin(.listening) { [self] in try play(clip.samples, rate: VoiceClip.rate) }
    }

    private func match() async throws -> Data {
        if let pack { return pack }
        guard let clip else { throw VoiceError.unreadable }
        guard ProcessInfo.processInfo.thermalState != .critical else { throw VoiceError.hot }
        let newPack = try await clip.encode()
        try Task.checkCancellation()
        pack = newPack
        return newPack
    }

    func preview() {
        begin(.matching) { [self] in
            guard ProcessInfo.processInfo.thermalState != .critical else { throw VoiceError.hot }
            let rows = try await match()
            let samples = try await narrator.kokoro.preview(rows)
            try Task.checkCancellation()
            activity = .previewing
            try play(samples, rate: kokoroSampleRate)
        }
    }

    func save(_ done: @escaping @MainActor () -> Void) {
        begin(.matching) { [self] in
            let rows = try await match()
            try Task.checkCancellation()
            do {
                let voice = try KokoroResources.custom.save(name: name, pack: rows)
                narrator.refreshVoices()
                narrator.chooseVoice("kokoro:\(voice.id)")
                done()
            } catch CustomVoices.Problem.duplicateName {
                notice = "You already have a voice with that name."
            } catch {
                notice = "Couldn’t save this voice. Check its name and available storage."
            }
            activity = nil
        }
    }

    private func play(_ samples: [Float], rate: Int) throws {
        narrator.pause()
        narrator.willPlay()
        narrator.activateAudio()
        ownsAudio = true
        let engine = AVAudioEngine()
        let player = AVAudioPlayerNode()
        guard let format = AVAudioFormat(standardFormatWithSampleRate: Double(rate), channels: 1),
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)),
              let channel = buffer.floatChannelData else { throw VoiceError.unavailable }
        buffer.frameLength = buffer.frameCapacity
        samples.withUnsafeBufferPointer {
            if let data = $0.baseAddress { channel[0].update(from: data, count: $0.count) }
        }
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: format)
        self.engine = engine
        try engine.start()
        let token = generation
        player.scheduleBuffer(buffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor in
                if self?.generation == token { self?.cancel() }
            }
        }
        player.play()
    }

    private func endAudio() {
        engine?.stop()
        engine = nil
        if ownsAudio {
            ownsAudio = false
            let session = AVAudioSession.sharedInstance()
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
            try? session.setCategory(.playback, mode: .spokenAudio)
        }
    }

    /** A call, other sound or leaving the app. Say so if it cost a recording. */
    func interrupt() {
        let lost = activity == .recording
        cancel()
        if lost { notice = "Recording was interrupted. Try again." }
    }

    /** Headphones were unplugged: a private recording must not carry on through the speaker. */
    func outputLost() {
        if activity == .listening || activity == .previewing { cancel() }
    }

    /** iOS stops an engine whose output changed. Without this the screen would still say it is playing. */
    func outputChanged(_ changed: AVAudioEngine?) {
        if let engine, engine === changed, !engine.isRunning { cancel() }
    }

    func cancel() {
        generation += 1
        operation?.cancel()
        operation = nil
        if let recorder {
            recorder.stop()
            try? FileManager.default.removeItem(at: recorder.url)
            self.recorder = nil
        }
        endAudio()
        activity = nil
    }
}
