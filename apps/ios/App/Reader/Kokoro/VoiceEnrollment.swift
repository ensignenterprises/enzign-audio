import AudioToolbox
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
        // Let Core Audio handle compressed packets, sample-rate conversion and the final partial
        // read together. The number of decoded frames need not match the container's estimate.
        func check(_ status: OSStatus) throws {
            if status != noErr { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
        }
        var opened: ExtAudioFileRef?
        try check(ExtAudioFileOpenURL(url as CFURL, &opened))
        guard let file = opened else { throw VoiceError.unreadable }
        defer { ExtAudioFileDispose(file) }
        var input = AudioStreamBasicDescription()
        var size = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        try check(ExtAudioFileGetProperty(file, kExtAudioFileProperty_FileDataFormat, &size, &input))
        guard (8_000...192_000).contains(input.mSampleRate), (1...8).contains(input.mChannelsPerFrame),
              let format = AVAudioFormat(standardFormatWithSampleRate: Double(rate), channels: 1),
              let block = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8192),
              let data = block.floatChannelData else { throw VoiceError.unreadable }
        try check(ExtAudioFileSetProperty(file, kExtAudioFileProperty_ClientDataFormat, size, format.streamDescription))
        var samples = [Float]()
        let maximum = rate * limit
        // Read one extra frame to distinguish exactly 30 seconds from a truncated import.
        while samples.count <= maximum {
            try Task.checkCancellation()
            var frames = min(block.frameCapacity, UInt32(maximum + 1 - samples.count))
            block.frameLength = frames
            try check(ExtAudioFileRead(file, &frames, block.mutableAudioBufferList))
            if frames == 0 { break }
            samples.append(contentsOf: UnsafeBufferPointer(start: data[0], count: Int(frames)))
        }
        let shortened = samples.count > maximum
        if shortened { samples.removeLast() }
        guard samples.count >= rate * 5 else { throw VoiceError.length }
        guard samples.allSatisfy(\.isFinite), samples.contains(where: { abs($0) > 0.01 }) else { throw VoiceError.quiet }
        guard samples.lazy.filter({ abs($0) >= 0.999 }).count < samples.count / 100 else { throw VoiceError.distorted }
        return VoiceClip(samples: samples, shortened: shortened)
    }

    func encode() async throws -> Data { try await VoiceMatcher.shared.pack(self) }
}

/** Matching can't be interrupted and needs a lot of memory, so a second one waits for the first. */
private actor VoiceMatcher {
    static let shared = VoiceMatcher()

    func pack(_ clip: VoiceClip) throws -> Data {
        try Task.checkCancellation()
        var invalid: Int32 = 0
        let model = try KokoroResources.file("voice.onnx")
        guard let session = model.path.withCString({ kokoro_open($0, &invalid) }) else { throw VoiceError.unavailable }
        defer { kokoro_close(session) }
        var pcm = clip.samples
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
