import AVFoundation
import EnzignCore
import Observation

/** Speaks one visible paragraph at a time with an installed Apple voice. */
@MainActor
@Observable
final class ReaderNarrator: NSObject, AVSpeechSynthesizerDelegate {
    private let speech = AVSpeechSynthesizer()
    private var current: AVSpeechUtterance?
    private var document: ReaderDocument?
    private(set) var position: ReaderPosition?
    private(set) var voices: [AVSpeechSynthesisVoice] = []
    private static let voiceKey = "reader.spokenVoice"
    var voiceID = UserDefaults.standard.string(forKey: voiceKey) ?? "" {
        didSet { UserDefaults.standard.set(voiceID, forKey: Self.voiceKey) }
    }

    override init() {
        super.init()
        speech.delegate = self
    }

    func refreshVoices() {
        let language = Locale.current.language.languageCode?.identifier
        voices = AVSpeechSynthesisVoice.speechVoices()
            .filter { $0.identifier.hasPrefix("com.apple.") && !$0.voiceTraits.contains(.isNoveltyVoice) }
            .sorted {
                let local = $0.language.hasPrefix(language ?? "")
                if local != $1.language.hasPrefix(language ?? "") { return local }
                if $0.quality != $1.quality { return $0.quality.rawValue > $1.quality.rawValue }
                return $0.name < $1.name
            }
        if !voices.contains(where: { $0.identifier == voiceID }) { voiceID = voices.first?.identifier ?? "" }
    }

    func start(_ book: ReaderDocument, at start: ReaderPosition) {
        stop()
        document = book
        speak(from: start)
    }

    func stop() {
        current = nil
        document = nil
        position = nil
        speech.stopSpeaking(at: .immediate)
    }

    private func speak(from start: ReaderPosition) {
        guard let document, let next = document.spokenPosition(startingAt: start),
              let voice = voices.first(where: { $0.identifier == voiceID }) else {
            stop()
            return
        }
        let utterance = AVSpeechUtterance(string: document.chapters[next.chapter].blocks[next.block])
        utterance.voice = voice
        current = utterance
        position = next
        speech.speak(utterance)
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in
            guard let current, ObjectIdentifier(current) == id, var next = position else { return }
            next.block += 1
            speak(from: next)
        }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in
            if let current, ObjectIdentifier(current) == id { stop() }
        }
    }
}
