import AVFoundation
import EnzignCore
import Foundation

@MainActor
final class KokoroPlayback {
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let format = AVAudioFormat(standardFormatWithSampleRate: Double(kokoroSampleRate), channels: 1)!
    private var active: UUID?
    private var complete = false

    init() {
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: format)
    }

    func stop() {
        active = nil
        player.stop()
        engine.stop()
    }

    func play(_ audio: KokoroAudio, onWord: (Int) -> Void) async throws {
        let frames = AVAudioFrameCount(audio.samples.count)
        guard let pcm = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames),
              let channel = pcm.floatChannelData?[0] else { throw KokoroError.noAudio }
        pcm.frameLength = frames
        audio.samples.withUnsafeBufferPointer { source in
            if let base = source.baseAddress { channel.update(from: base, count: source.count) }
        }
        let token = UUID()
        active = token
        complete = false
        if !engine.isRunning { try engine.start() }
        player.scheduleBuffer(pcm, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor in
                if self?.active == token { self?.complete = true }
            }
        }
        player.play()
        defer {
            if active == token {
                active = nil
                player.stop()
            }
        }
        var word = 0
        var lastHead: Int64 = -1
        var stalled = 0
        let latency = Int64(engine.outputNode.presentationLatency * format.sampleRate)
        while active == token {
            try Task.checkCancellation()
            let rendered = player.lastRenderTime.flatMap { player.playerTime(forNodeTime: $0)?.sampleTime } ?? 0
            let head = complete ? Int64(frames) : rendered - latency
            while word < audio.words.count && audio.words[word].sample <= head {
                onWord(audio.words[word].offset)
                word += 1
            }
            if complete { return }
            stalled = head == lastHead ? stalled + 1 : 0
            guard stalled < 250 else { throw KokoroError.noAudio }
            lastHead = head
            try await Task.sleep(for: .milliseconds(8))
        }
        throw CancellationError()
    }
}
