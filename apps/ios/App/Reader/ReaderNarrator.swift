import AVFoundation
import EnzignCore
import Foundation
import NaturalLanguage
import Observation
import UIKit

enum ReaderSleep: String, CaseIterable {
    case off = "Off", fifteen = "15 minutes", thirty = "30 minutes", chapter = "End of chapter"
}

/** App-owned speech and progress stay active when the reader page closes. */
@MainActor
@Observable
final class ReaderNarrator: NSObject, AVSpeechSynthesizerDelegate {
    private let speech = AVSpeechSynthesizer()
    private let kokoro = KokoroModel()
    @ObservationIgnored private lazy var pcm = KokoroPlayback()
    private var naturalTask: Task<Void, Never>?
    private var memoryWatch: Task<Void, Never>?
    private var naturalDisabled = false
    private var systemVoices: [AVSpeechSynthesisVoice] = []
    private var current: AVSpeechUtterance?
    private var words: [NSRange] = []
    private var spokenFrom = 0
    private var hasBoundary = false
    private var estimate: Task<Void, Never>?
    private var checkpoint: Task<Void, Never>?
    private var sleepTask: Task<Void, Never>?
    private(set) var session: ReaderSession?
    private(set) var position: ReaderPosition?
    private(set) var chapter: Int?
    private(set) var isPlaying = false
    private(set) var voices: [ReaderVoice] = []
    private(set) var voiceNotice: String?
    private(set) var speed: Float = 1
    private(set) var sleep: ReaderSleep = .off
    @ObservationIgnored var willPlay: () -> Void = {}
    @ObservationIgnored var activateAudio: () -> Void = {}
    @ObservationIgnored var updateControls: () -> Void = {}
    private static let voiceKey = "reader.spokenVoice"
    var voiceID = UserDefaults.standard.string(forKey: voiceKey) ?? "" {
        didSet {
            UserDefaults.standard.set(voiceID, forKey: Self.voiceKey)
            if voiceID != oldValue && isPlaying, let at = position { speak(from: at) }
        }
    }

    override init() {
        super.init()
        speech.delegate = self
        memoryWatch = Task { [weak self] in
            for await _ in NotificationCenter.default.notifications(named: UIApplication.didReceiveMemoryWarningNotification) {
                guard let self else { return }
                await kokoro.release()
            }
        }
    }

    func refreshVoices() {
        let language = Locale.current.language.languageCode?.identifier
        systemVoices = AVSpeechSynthesisVoice.speechVoices()
            .filter { $0.identifier.hasPrefix("com.apple.") && !$0.voiceTraits.contains(.isNoveltyVoice) }
            .sorted {
                let local = $0.language.hasPrefix(language ?? "")
                if local != $1.language.hasPrefix(language ?? "") { return local }
                if $0.quality != $1.quality { return $0.quality.rawValue > $1.quality.rawValue }
                return $0.name < $1.name
            }
        voices = systemVoices.map { ReaderVoice(identifier: $0.identifier, label: "\($0.name) · \($0.language)") }
            + KokoroResources.voices()
        if !voices.contains(where: { $0.identifier == voiceID }) { voiceID = voices.first?.identifier ?? "" }
    }

    func start(_ next: ReaderSession, at start: ReaderPosition) {
        if session != nil && session !== next { stop() }
        session = next
        voiceNotice = nil
        seek(start, play: true)
    }

    private var yielded = false
    var controlsSession: ReaderSession? { yielded ? nil : session }

    func yieldControls() {
        pause()
        yielded = true
        setSleep(.off)
        updateControls()
    }

    func play() {
        guard let at = session?.position, !isPlaying else { return }
        if voices.isEmpty { refreshVoices() }
        guard !voiceID.isEmpty else { return }
        yielded = false
        willPlay()
        activateAudio()
        isPlaying = true
        speak(from: at)
        updateControls()
        checkpoint?.cancel()
        checkpoint = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(12)) } catch { break }
                self?.session?.save()
            }
        }
    }

    func pause() {
        guard isPlaying else { return }
        isPlaying = false
        cancelSpeech()
        checkpoint?.cancel()
        session?.save()
        updateControls()
    }

    func toggle() { isPlaying ? pause() : play() }

    func stop() {
        let hadSession = session != nil
        pause()
        session?.save()
        session = nil
        position = nil
        chapter = nil
        setSleep(.off)
        if hadSession { updateControls() }
    }

    func stopShared() {
        if let origin = session?.origin, case .shared = origin { stop() }
    }

    func seek(_ at: ReaderPosition, play shouldPlay: Bool) {
        pause()
        move(to: at)
        session?.save()
        if shouldPlay { play() } else { updateControls() }
    }

    func skip(forward: Bool) {
        guard let document = session?.document, let at = session?.position else { return }
        seek(document.words.skipSentence(at: at, forward: forward), play: isPlaying)
    }

    func rate(_ value: Float) {
        speed = min(3, max(0.5, value))
        if isPlaying, let at = position { speak(from: at) }
        updateControls()
    }

    func setSleep(_ value: ReaderSleep) {
        sleepTask?.cancel()
        sleep = value
        guard value == .fifteen || value == .thirty else { return }
        let seconds = value == .fifteen ? 900 : 1800
        sleepTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(seconds)) } catch { return }
            self?.sleep = .off
            self?.pause()
        }
    }

    private func move(to at: ReaderPosition) {
        position = at
        if chapter != at.chapter { chapter = at.chapter }
        session?.move(to: at)
    }

    private func cancelSpeech() {
        current = nil
        naturalTask?.cancel()
        if naturalTask != nil { pcm.stop() }
        naturalTask = nil
        estimate?.cancel()
        speech.stopSpeaking(at: .immediate)
    }

    private func speak(from start: ReaderPosition) {
        cancelSpeech()
        if voiceID.hasPrefix("kokoro:") {
            if naturalDisabled {
                useSystemVoice(from: start)
            } else {
                speakNatural(from: start)
            }
        } else if let voice = systemVoices.first(where: { $0.identifier == voiceID }) {
            voiceNotice = nil
            speakSystem(from: start, voice: voice)
        } else {
            pause()
        }
    }

    private func useSystemVoice(from at: ReaderPosition, language: String? = nil) {
        let voice: AVSpeechSynthesisVoice?
        if let language {
            voice = systemVoices.first { $0.language == language || $0.language.hasPrefix(language + "-") }
        } else {
            let region = voiceID.hasPrefix("kokoro:b") ? "en-GB" : "en-US"
            voice = systemVoices.first { $0.language == region } ?? systemVoices.first
        }
        guard let voice else {
            voiceNotice = "Install an offline system voice to continue narration."
            pause()
            return
        }
        voiceNotice = "Using an offline system voice."
        speakSystem(from: at, voice: voice)
    }

    private func speakSystem(from start: ReaderPosition, voice: AVSpeechSynthesisVoice) {
        guard let document = session?.document else { pause(); return }
        var next: ReaderPosition? = start
        while let at = next {
            let text = document.words.text(chapter: at.chapter, block: at.block)
            words = readerWords(text)
            if words.indices.contains(at.offset) {
                spokenFrom = words[at.offset].location
                let utterance = AVSpeechUtterance(string: (text as NSString).substring(from: spokenFrom))
                utterance.voice = voice
                let base = AVSpeechUtteranceDefaultSpeechRate
                utterance.rate = speed <= 1 ? base * speed : base + (AVSpeechUtteranceMaximumSpeechRate - base) * (speed - 1) / 2
                current = utterance
                hasBoundary = false
                move(to: at)
                speech.speak(utterance)
                estimateWords(from: at)
                return
            }
            next = document.words.nextBlock(after: at)
        }
        finished()
    }

    private func speakNatural(from start: ReaderPosition) {
        guard let document = session?.document else { pause(); return }
        let text = document.words.text(chapter: start.chapter, block: start.block) as NSString
        let ranges = readerWords(text as String)
        guard ranges.indices.contains(start.offset) else { advance(after: start); return }
        let first = ranges[start.offset].location
        let from = first > 0 && text.character(at: first - 1) == 36 ? first - 1 : first
        let excerpt = text.substring(from: from)
        if let language = nonEnglishLanguage(excerpt) {
            useSystemVoice(from: start, language: language)
            return
        }
        let id = String(voiceID.dropFirst("kokoro:".count))
        let rate = speed
        move(to: start)
        naturalTask = Task { [weak self] in
            guard let self else { return }
            do {
                let chunks = try await kokoro.chunks(excerpt, british: id.hasPrefix("b"))
                let passage = try KokoroPassage(model: kokoro, chunks: chunks, id: id, speed: rate)
                var next = try await passage.next()
                while let audio = next {
                    try Task.checkCancellation()
                    let prefetch = Task { try await passage.next() }
                    defer { prefetch.cancel() }
                    try await pcm.play(audio) { offset in
                        let index = readerWord(at: from + offset, in: ranges)
                        move(to: document.words.position(chapter: start.chapter, block: start.block, offset: index))
                    }
                    next = try await prefetch.value
                }
                try Task.checkCancellation()
                advance(after: start)
            } catch {
                guard !Task.isCancelled else { return }
                if (error as? KokoroError) != .unsupportedText {
                    naturalDisabled = true
                    await kokoro.release()
                }
                guard !Task.isCancelled else { return }
                pcm.stop()
                useSystemVoice(from: position ?? start)
            }
        }
    }

    private func nonEnglishLanguage(_ text: String) -> String? {
        let excerpt = String(text.prefix(600))
        guard readerWords(excerpt).count >= 5 else { return nil }
        let detector = NLLanguageRecognizer()
        detector.processString(excerpt)
        guard let best = detector.languageHypotheses(withMaximum: 1).first,
              best.key != .english, best.value >= 0.7 else { return nil }
        return best.key.rawValue
    }

    private func advance(after at: ReaderPosition) {
        guard let document = session?.document, let next = document.words.nextBlock(after: at) else { finished(); return }
        if at.chapter != next.chapter {
            move(to: next)
            session?.save()
            if sleep == .chapter {
                setSleep(.off)
                pause()
                return
            }
            updateControls()
        }
        speak(from: next)
    }

    private func estimateWords(from start: ReaderPosition) {
        estimate = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(650)) } catch { return }
            guard let self, !hasBoundary, let document = session?.document else { return }
            let ranges = words
            for index in (start.offset + 1)..<ranges.count {
                let characters = ranges[index].location - ranges[index - 1].location
                do { try await Task.sleep(for: .seconds(Double(characters) / Double(15 * speed))) } catch { return }
                guard !hasBoundary else { return }
                move(to: document.words.position(chapter: start.chapter, block: start.block, offset: index))
            }
        }
    }

    private func finished() {
        if var at = position { at.percent = 100; move(to: at) }
        setSleep(.off)
        pause()
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, willSpeakRangeOfSpeechString range: NSRange,
                                       utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in
            guard let current, ObjectIdentifier(current) == id, let at = position, let document = session?.document else { return }
            let character = spokenFrom + range.location
            let index = readerWord(at: character, in: words)
            guard words.indices.contains(index), NSLocationInRange(character, words[index]) else { return }
            hasBoundary = true
            move(to: document.words.position(chapter: at.chapter, block: at.block, offset: index))
        }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in
            guard let current, ObjectIdentifier(current) == id, let at = position else { return }
            advance(after: at)
        }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in
            if let current, ObjectIdentifier(current) == id { pause() }
        }
    }
}
