import AVFoundation
import Combine
import EnzignCore
import SwiftUI
import UniformTypeIdentifiers

struct VoiceLibrary: View {
    let narrator: ReaderNarrator
    @State private var adding = false
    @State private var removing: ReaderVoice?
    @State private var failed = false
    private let prefix = "kokoro:" + CustomVoices.prefix

    var body: some View {
        List {
            Section {
                if KokoroResources.canAddVoices {
                    Button("Add custom voice", systemImage: "mic.badge.plus") { adding = true }
                }
                ForEach(narrator.voices.filter { $0.identifier.hasPrefix(prefix) }, id: \.identifier) { voice in
                    choice(voice).swipeActions {
                        Button("Delete", role: .destructive) { removing = voice }
                    }
                }
            } header: { Text("My voices") } footer: {
                Text("Custom voices stay on this device. Swipe left on a voice to delete it.")
            }
            Section("Included voices") {
                ForEach(narrator.voices.filter {
                    $0.identifier.hasPrefix("kokoro:") && !$0.identifier.hasPrefix(prefix)
                }, id: \.identifier) { choice($0) }
            }
            Section("System voices") {
                ForEach(narrator.voices.filter { !$0.identifier.hasPrefix("kokoro:") }, id: \.identifier) { choice($0) }
            }
        }
        .navigationTitle("Voices")
        .sheet(isPresented: $adding) { AddVoiceView(narrator: narrator) }
        .alert("Delete this custom voice?", isPresented: Binding(
            get: { removing != nil }, set: { if !$0 { removing = nil } }
        ), presenting: removing) { voice in
            Button("Delete", role: .destructive) {
                do {
                    if narrator.voiceID == voice.identifier { narrator.pause() }
                    try KokoroResources.custom.remove(String(voice.identifier.dropFirst("kokoro:".count)))
                    narrator.prepareVoices()
                    narrator.chooseVoice(narrator.voiceID)
                } catch { failed = true }
            }
            Button("Cancel", role: .cancel) {}
        } message: { voice in Text("This removes \(voice.label) from this device.") }
        .alert("Couldn’t delete the voice.", isPresented: $failed) { Button("OK", role: .cancel) {} }
    }

    private func choice(_ voice: ReaderVoice) -> some View {
        Button {
            narrator.chooseVoice(voice.identifier)
        } label: {
            HStack {
                Text(voice.label).foregroundStyle(.primary)
                Spacer()
                if voice.identifier == narrator.voiceID { Image(systemName: "checkmark") }
            }
        }.accessibilityAddTraits(voice.identifier == narrator.voiceID ? .isSelected : [])
    }
}

private struct AddVoiceView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var editor: VoiceEditor
    @State private var importing = false
    private var busy: Bool { editor.activity != nil }
    private var ready: Bool {
        !busy && editor.clip != nil && editor.allowed &&
            !editor.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    init(narrator: ReaderNarrator) {
        _editor = State(initialValue: VoiceEditor(narrator))
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Read this aloud") {
                    Text("By the time we reached the lake, the morning fog had lifted. A small blue boat rocked gently by the dock. “Can you hear that?” I asked. Somewhere across the water, a bird called twice, and the whole valley went quiet.")
                        .font(.system(.body, design: .serif)).lineSpacing(4).padding(.vertical, 6)
                    Text("Speak naturally in a quiet room for 5–30 seconds. Use your own voice or one you have permission to use.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Section {
                    if let activity = editor.activity {
                        if activity == .recording {
                            ProgressView("Recording · \(editor.elapsed) of 30 s", value: Double(editor.elapsed), total: 30)
                                .monospacedDigit()
                        } else {
                            HStack { ProgressView(); Text(activity.rawValue) }
                        }
                        Button("Stop", systemImage: "stop.circle", action: editor.stop)
                    } else {
                        Button(editor.clip == nil ? "Record" : "Record again", systemImage: "mic.fill", action: editor.record)
                        Button("Import audio", systemImage: "folder") { importing = true }
                    }
                    if let notice = editor.notice { Text(notice).font(.callout) }
                } footer: {
                    Text("You’ll hear an English approximation of the voice. Only the name and voice profile are saved on this device.")
                }
                if let clip = editor.clip {
                    Section("Your voice") {
                        TextField("Voice name", text: $editor.name)
                            .onChange(of: editor.name) { editor.name = String(editor.name.prefix(40)) }
                        Button("Listen to recording · \(clip.samples.count / VoiceClip.rate) s",
                               systemImage: "waveform", action: editor.listen)
                        Button("Preview narration", systemImage: "play.fill", action: editor.preview)
                        Text("“The last train pulled away just as the station clock struck nine.”")
                            .font(.footnote).foregroundStyle(.secondary)
                        Toggle("This is my voice, or I have this person’s permission.", isOn: $editor.allowed)
                    }.disabled(busy)
                }
            }
            .navigationTitle("Add custom voice")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save and use") { editor.save { dismiss() } }
                        .disabled(!ready)
                }
            }
        }
        .presentationDetents([.large])
        .onAppear { editor.attach() }
        .onDisappear { editor.close() }
        .onChange(of: phase) { if phase == .background { editor.interrupt() } }
        .modifier(SoundChanges(editor: editor))
        .fileImporter(isPresented: $importing, allowedContentTypes: [.audio]) { result in
            switch result {
            case .success(let url): editor.open(url)
            case .failure: editor.notice = "Couldn’t open this file. Try another recording."
            }
        }
    }
}

/** Calls, unplugged headphones and other output changes while a voice is recorded or played. */
private struct SoundChanges: ViewModifier {
    let editor: VoiceEditor

    // Route and engine changes arrive on audio threads.
    private func on(_ name: Notification.Name) -> some Publisher<Notification, Never> {
        NotificationCenter.default.publisher(for: name).receive(on: DispatchQueue.main)
    }

    private func value(_ note: Notification, _ key: String) -> UInt? { note.userInfo?[key] as? UInt }

    func body(content: Content) -> some View {
        content
            .onReceive(on(AVAudioSession.interruptionNotification)) { note in
                let began = AVAudioSession.InterruptionType.began.rawValue
                if value(note, AVAudioSessionInterruptionTypeKey) == began { editor.interrupt() }
            }
            .onReceive(on(AVAudioSession.routeChangeNotification)) { note in
                let unplugged = AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue
                if value(note, AVAudioSessionRouteChangeReasonKey) == unplugged { editor.outputLost() }
            }
            .onReceive(on(.AVAudioEngineConfigurationChange)) { editor.outputChanged($0.object as? AVAudioEngine) }
    }
}
