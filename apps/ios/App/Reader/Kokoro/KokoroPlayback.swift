import AVFoundation
import EnzignCore
import Foundation

/** One unbroken stream for a whole reading. Starting the player for every piece would add a halt between them. */
@MainActor
final class KokoroPlayback {
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let format = AVAudioFormat(standardFormatWithSampleRate: Double(kokoroSampleRate), channels: 1)!
    private var active: UUID?
    /** Silence keeps the player's clock running while the next piece is prepared. */
    private let cushion = kokoroSampleRate / 4
    /** Called when headphones or speakers change, which stops the engine. */
    var outputChanged: () -> Void = {}

    init() {
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: format)
        NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.active != nil, !self.engine.isRunning else { return }
                self.outputChanged()
            }
        }
    }

    func stop() {
        active = nil
        player.stop()
        engine.stop()
    }

    /** Plays until the queue ends, or until `heard` returns false for a word that starts. */
    func play(_ queue: SpeechQueue, heard: (ReaderPosition) -> Bool) async throws {
        let token = UUID()
        active = token
        defer { if active == token { stop() } }
        if !engine.isRunning { try engine.start() }
        var marks: [(at: Int64, place: ReaderPosition)] = []
        var patience = SpeechPatience()
        var scheduled: Int64 = 0
        var speechEnd: Int64 = 0
        var lastHead: Int64 = -1
        var stalled = 0
        var begun = false
        while active == token {
            try Task.checkCancellation()
            guard stalled < 250 else { throw KokoroError.noAudio }
            guard engine.isRunning else {
                // A call or a new output stopped the engine, and will pause or restart this reading. Starting the
                // player without its engine would crash.
                stalled += 1
                try await Task.sleep(for: .milliseconds(8))
                continue
            }
            let rendered = scheduled == 0 ? 0 : renderedSamples()
            // A blocked main thread can let the clock run past the last buffer.
            scheduled = max(scheduled, rendered)
            while scheduled - rendered < Int64(2 * kokoroSampleRate), let speech = try queue.next() {
                marks += speech.words.map { (scheduled + Int64($0.sample), $0.place) }
                try schedule(speech.samples)
                scheduled += Int64(speech.samples.count)
                speechEnd = scheduled
                patience.spoke(speech.samples.count)
            }
            if speechEnd > 0 && scheduled - rendered < Int64(cushion) {
                try schedule([Float](repeating: 0, count: cushion))
                scheduled += Int64(cushion)
                if queue.ending == nil { try patience.waited(cushion) }
            }
            if speechEnd > 0 && !begun {
                player.play()
                begun = true
            }

            let head = rendered - Int64(engine.outputNode.presentationLatency * format.sampleRate)
            while let mark = marks.first, mark.at <= head {
                marks.removeFirst()
                if !heard(mark.place) { return }
            }
            if queue.ending != nil && (speechEnd == 0 || head >= speechEnd) { return }
            stalled = scheduled > rendered && rendered == lastHead ? stalled + 1 : 0
            lastHead = rendered
            try await Task.sleep(for: .milliseconds(8))
        }
        throw CancellationError()
    }

    private func renderedSamples() -> Int64 {
        max(0, player.lastRenderTime.flatMap { player.playerTime(forNodeTime: $0)?.sampleTime } ?? 0)
    }

    private func schedule(_ samples: [Float]) throws {
        guard !samples.isEmpty else { return }
        guard let pcm = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)),
              let channel = pcm.floatChannelData?[0] else { throw KokoroError.noAudio }
        pcm.frameLength = AVAudioFrameCount(samples.count)
        samples.withUnsafeBufferPointer { source in
            if let base = source.baseAddress { channel.update(from: base, count: source.count) }
        }
        player.scheduleBuffer(pcm)
    }
}
