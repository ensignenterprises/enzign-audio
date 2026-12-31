import AVFoundation
@testable import EnzignArchive
import EnzignCore
import XCTest

final class CustomVoiceImportTests: XCTestCase {
    /** Exercise the installed app's assets and Voice Memos import without a microphone or personal audio. */
    func testM4AReadingBecomesANarrationPreview() async throws {
        let purpose = Bundle.main.object(forInfoDictionaryKey: "NSMicrophoneUsageDescription") as? String
        XCTAssertFalse(try XCTUnwrap(purpose).isEmpty)

        let model = KokoroModel()
        let reading = KokoroReading(
            model: model, id: "af_heart", speed: 1,
            index: .preview("By the time we reached the lake, the morning fog had lifted. A small blue boat rocked gently by the dock. Somewhere across the water, a bird called twice."),
            start: ReaderPosition(), languages: []
        )
        var samples: [Float] = []
        while case .speech(let speech) = try await reading.next() {
            samples += speech.samples
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
        defer { try? FileManager.default.removeItem(at: url) }
        try writeRecording(samples, to: url)

        let clip = try await VoiceClip.decode(url)
        XCTAssertFalse(clip.shortened)
        XCTAssertEqual(Double(clip.samples.count) / Double(VoiceClip.rate),
                       Double(samples.count) / Double(kokoroSampleRate), accuracy: 0.25)
        let pack = try await clip.encode()
        XCTAssertEqual(pack.count, CustomVoices.bytes)
        let preview = try await model.preview(pack)
        XCTAssertGreaterThan(preview.count, kokoroSampleRate)
        XCTAssertTrue(preview.contains { abs($0) > 0.01 })
        XCTAssertTrue(FileManager.default.fileExists(atPath: url.path))
    }

    func testVoiceMemoSampleRate() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
        defer { try? FileManager.default.removeItem(at: url) }
        let rate = 48_000
        let samples = (0..<(rate * 6)).map { Float(sin(Double($0) * 0.04)) }
        try writeRecording(samples, to: url, rate: rate)
        let clip = try await VoiceClip.decode(url)
        XCTAssertEqual(Double(clip.samples.count) / Double(VoiceClip.rate), 6, accuracy: 0.1)
        XCTAssertFalse(clip.shortened)
    }

    func testRecorderFormatAndThirtySecondLimit() async throws {
        for seconds in [5, 30, 31] {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".caf")
            defer { try? FileManager.default.removeItem(at: url) }
            do {
                let file = try AVAudioFile(forWriting: url, settings: [
                    AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Double(VoiceClip.rate),
                    AVNumberOfChannelsKey: 1, AVLinearPCMBitDepthKey: 16
                ])
                let frames = AVAudioFrameCount(VoiceClip.rate)
                let block = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: frames))
                block.frameLength = frames
                let channel = try XCTUnwrap(block.floatChannelData)[0]
                for index in 0..<VoiceClip.rate { channel[index] = Float(sin(Double(index) * 0.1)) * 0.2 }
                for _ in 0..<seconds { try file.write(from: block) }
            }
            let clip = try await VoiceClip.decode(url)
            XCTAssertEqual(clip.samples.count, min(seconds, 30) * VoiceClip.rate)
            XCTAssertEqual(clip.shortened, seconds > 30)
        }
    }

    private func writeRecording(_ samples: [Float], to url: URL, rate: Int = kokoroSampleRate) throws {
        let file = try AVAudioFile(forWriting: url, settings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: Double(rate),
            AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 64_000
        ])
        let frames = AVAudioFrameCount(samples.count)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: frames))
        buffer.frameLength = frames
        let channel = try XCTUnwrap(buffer.floatChannelData)[0]
        for index in samples.indices { channel[index] = samples[index] * 0.6 }
        try file.write(from: buffer)
    }
}
