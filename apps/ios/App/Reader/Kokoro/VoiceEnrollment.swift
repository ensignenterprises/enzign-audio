import AVFoundation
import EnzignCore
import KokoroRuntime

enum VoiceError: LocalizedError {
    case length, quiet, distorted, unreadable, unavailable, permission, record, hot

    var errorDescription: String? {
        switch self {
        case .length: return "Use a recording between 5 and 30 seconds long."
        case .quiet: return "We need more clear speech. Move closer to the microphone and read a little longer."
        case .distorted: return "The recording is distorted. Move a little farther from the microphone."
        case .unreadable: return "Try another recording, such as a Voice Memos file or a WAV."
        case .unavailable: return "Couldn’t create this voice. Please try another recording."
        case .permission: return "Allow microphone access in Settings to record, or import an audio file."
        case .record: return "Couldn’t start recording. Check your microphone and try again."
        case .hot: return "Let your device cool down before creating or previewing a voice."
        }
    }
}

/** The raw sample is only needed in the editor. Read at most 30 seconds, even from a long import. */
struct VoiceClip: Sendable {
    let samples: [Float]
    let shortened: Bool
    static let rate = 16_000
    static let limit = 30

    static func decode(_ url: URL) async throws -> VoiceClip {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let file = try AVAudioFile(forReading: url)
        let input = file.processingFormat
        guard input.sampleRate.isFinite, (8_000...192_000).contains(input.sampleRate),
              (1...8).contains(input.channelCount),
              let format = AVAudioFormat(standardFormatWithSampleRate: Double(rate), channels: 1),
              let converter = AVAudioConverter(from: input, to: format),
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(rate * limit)),
              let source = AVAudioPCMBuffer(pcmFormat: input, frameCapacity: 8192) else { throw VoiceError.unreadable }
        converter.downmix = true
        var error: NSError?
        var failed = false
        let status = converter.convert(to: buffer, error: &error) { requested, state in
            do {
                try file.read(into: source, frameCount: min(requested, source.frameCapacity))
                if source.frameLength > 0 {
                    state.pointee = .haveData
                    return source
                }
            } catch { failed = true }
            state.pointee = .endOfStream
            return nil
        }
        try Task.checkCancellation()
        guard !failed, status != .error, let data = buffer.floatChannelData else { throw VoiceError.unreadable }
        let samples = Array(UnsafeBufferPointer(start: data[0], count: Int(buffer.frameLength)))
        guard samples.count >= rate * 5 else { throw VoiceError.length }
        guard samples.allSatisfy(\.isFinite), samples.contains(where: { abs($0) > 0.01 }) else { throw VoiceError.quiet }
        guard samples.lazy.filter({ abs($0) >= 0.999 }).count < samples.count / 100 else { throw VoiceError.distorted }
        return VoiceClip(samples: samples, shortened: Double(file.length) > input.sampleRate * Double(limit))
    }

    func encode() async throws -> Data {
        try Task.checkCancellation()
        var invalid: Int32 = 0
        let model = try KokoroResources.file("voice.onnx")
        guard let session = model.path.withCString({ kokoro_open($0, &invalid) }) else { throw VoiceError.unavailable }
        defer { kokoro_close(session) }
        var pcm = samples
        var output = [Float](repeating: 0, count: CustomVoices.bytes / 4)
        let result = pcm.withUnsafeMutableBufferPointer { input in
            output.withUnsafeMutableBufferPointer { rows in
                kokoro_enroll(session, input.baseAddress, input.count, rows.baseAddress, rows.count)
            }
        }
        if result < 0 { throw VoiceError.quiet }
        guard result > 0 else { throw VoiceError.unavailable }
        try Task.checkCancellation()
        let pack = output.withUnsafeBytes { Data($0) }
        try CustomVoices.validate(pack)
        return pack
    }
}

extension KokoroModel {
    func preview(_ pack: Data) throws -> [Float] {
        let index = ReaderWordIndex.preview("The last train pulled away just as the station clock struck nine.")
        var script = NarrationScript(index, from: ReaderPosition(), pronunciation: try pronunciation(british: false)) { _ in nil }
        var samples: [Float] = []
        while case .speak(let piece) = script.next() {
            let tokens = try piece.tokens(vocabulary())
            let speech = try render(tokens.ids, style: pack, speed: bookPace)
            samples += try piece.paced(speech, tokens: tokens, speed: 1).samples
        }
        guard !samples.isEmpty else { throw VoiceError.unavailable }
        return samples
    }
}
