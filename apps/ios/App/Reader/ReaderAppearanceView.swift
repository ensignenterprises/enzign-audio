import EnzignCore
import SwiftUI

/** The layout, the text, the light and the voice. */
struct ReaderAppearanceView: View {
    let model: ReaderModel
    let narrator: ReaderNarrator
    let light: ReaderLight
    /** The size while the slider moves. */
    @Binding var textSize: Double?
    let shownSize: Int
    let saveSize: () -> Void

    var body: some View {
        NavigationStack {
            Form {
                ReaderLayoutPicker(model: model)
                Picker("Font", selection: Binding(
                    get: { model.settings.font },
                    set: { var settings = model.settings; settings.font = $0; model.save(settings) }
                )) {
                    Text("Serif").tag(ReaderFont.serif)
                    Text("Sans serif").tag(ReaderFont.sansSerif)
                }
                .pickerStyle(.segmented)
                VStack {
                    Text("\(shownSize)").font(.title3).monospacedDigit().accessibilityHidden(true)
                    Slider(value: Binding(get: { Double(shownSize) }, set: { textSize = $0 }),
                           in: Double(ReaderSettings.textSizes.lowerBound)...Double(ReaderSettings.textSizes.upperBound), step: 1) {
                        Text("Text size")
                    } minimumValueLabel: {
                        Text("A").font(.system(size: 16, design: .serif))
                    } maximumValueLabel: {
                        Text("A").font(.system(size: 34, design: .serif))
                    } onEditingChanged: { editing in
                        if !editing { saveSize() }
                    }
                    .accessibilityValue("\(shownSize)")
                }
                ReaderBrightnessRow(model: model, light: light)
                Toggle("Dim words already read", isOn: Binding(
                    get: { model.settings.dimRead },
                    set: { var settings = model.settings; settings.dimRead = $0; model.save(settings) }
                ))
                Slider(value: Binding(get: { narrator.speed }, set: { narrator.rate($0) }), in: 0.5...3, step: 0.25) {
                    Text("Narration speed")
                }
                Text("\(narrator.speed.formatted())×")
                Section("Narration") {
                    ReaderVoiceChoices(narrator: narrator)
                    Picker("All voices", selection: Binding(get: { narrator.voiceID }, set: narrator.chooseVoice)) {
                        ForEach(narrator.voices, id: \.identifier) { voice in
                            Text(voice.label).tag(voice.identifier)
                        }
                    }.pickerStyle(.navigationLink)
                    Text("Narration runs on this device.")
                        .font(.footnote)
                }
            }
            .navigationTitle("Text and voice")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear { narrator.prepareVoices() }
        }
        .presentationDetents([.medium, .large])
        // The page behind stays bright, to show each size while the slider moves.
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
    }
}

private struct ReaderLayoutPicker: View {
    let model: ReaderModel

    var body: some View {
        HStack(spacing: 8) {
            ForEach(ReaderLayout.allCases, id: \.self) { layout in
                let chosen = model.settings.layout == layout
                Button {
                    var settings = model.settings
                    settings.layout = layout
                    model.save(settings)
                } label: {
                    VStack(spacing: 8) {
                        ReaderLayoutPicture(layout: layout).frame(width: 34, height: 58)
                        Text(layout.rawValue.capitalized).font(.footnote).lineLimit(1).minimumScaleFactor(0.7)
                    }
                    .foregroundStyle(chosen ? Theme.ivory : Theme.muted)
                    .frame(maxWidth: .infinity).padding(.vertical, 10)
                    .background(chosen ? Theme.surfaceVariant : .clear, in: RoundedRectangle(cornerRadius: 8))
                    .overlay { RoundedRectangle(cornerRadius: 8).stroke(chosen ? Theme.ivory : .clear) }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(chosen ? .isSelected : [])
            }
        }
        .accessibilityElement(children: .contain).accessibilityLabel("Layout")
    }
}

/** A small page with its lines, and dots where the buttons are. */
private struct ReaderLayoutPicture: View {
    let layout: ReaderLayout

    var body: some View {
        Canvas { context, size in
            var faint = context
            faint.opacity = 0.55
            let line = { (from: CGPoint, to: CGPoint) in
                faint.stroke(Path { $0.move(to: from); $0.addLine(to: to) }, with: .foreground, lineWidth: 1.5)
            }
            let page = CGRect(origin: .zero, size: size).insetBy(dx: 0.75, dy: 0.75)
            faint.stroke(Path(roundedRect: page, cornerRadius: 3), with: .foreground, lineWidth: 1.5)
            let left: CGFloat = layout == .left ? 14 : 6, right = size.width - (layout == .right ? 14 : 6)
            let first: CGFloat = layout.isSide ? 10 : layout == .bottom ? 9 : 17
            for row in 0..<(layout.isSide ? 7 : 5) {
                let y = first + CGFloat(row) * 6
                line(CGPoint(x: left, y: y), CGPoint(x: right, y: y))
            }
            if layout.isSide {
                let x = layout == .left ? 10 : size.width - 10
                line(CGPoint(x: x, y: 0), CGPoint(x: x, y: size.height))
            }
            for dot in dots {
                context.fill(Path(roundedRect: CGRect(x: dot.x - 2, y: dot.y - 1.5, width: 4, height: 3), cornerRadius: 1.5), with: .foreground)
            }
        }
        .accessibilityHidden(true)
    }

    private var dots: [CGPoint] {
        let across = { (y: CGFloat) in [8, 17, 26].map { CGPoint(x: $0, y: y) } }
        let down = { (x: CGFloat) in [9, 16, 23, 43, 50].map { CGPoint(x: x, y: $0) } }
        return switch layout {
        case .standard: across(8) + across(50)
        case .right: down(29)
        case .left: down(5)
        case .bottom: across(43) + across(50)
        }
    }
}
