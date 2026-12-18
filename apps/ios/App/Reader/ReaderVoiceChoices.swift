import EnzignCore
import SwiftUI

extension ReaderNarrator {
    func prepareVoices() {
        refreshVoices()
        // Earlier builds persisted the system default even without a picker selection.
        let saved = UserDefaults.standard.string(forKey: "reader.selectedNarrator")
        if let preferred = ReaderListening.preferred(in: voices.map(\.identifier), saved: saved),
           voiceID != preferred {
            voiceID = preferred
        }
    }

    func chooseVoice(_ id: String) {
        UserDefaults.standard.set(id, forKey: "reader.selectedNarrator")
        voiceID = id
    }
}

struct ReaderVoiceChoices: View {
    let narrator: ReaderNarrator

    var body: some View {
        let available = narrator.voices.map(\.identifier)
        ForEach(ReaderListening.recommended.filter(available.contains), id: \.self) { id in
            Button {
                narrator.chooseVoice(id)
            } label: {
                HStack {
                    Text(id == "kokoro:af_heart" ? "Heart" : "Michael")
                    Spacer()
                    if narrator.voiceID == id { Image(systemName: "checkmark") }
                }
            }
        }
    }
}
