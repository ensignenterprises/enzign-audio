import EnzignCore
import Observation
import SwiftUI
import UIKit

/** Lights the screen while a book is open, and gives it back as it was. */
@MainActor
@Observable
final class ReaderLight {
    static let percents = 5.0...100.0
    /** What the slider shows. Nil leaves the light to the device. */
    private(set) var percent: Int?
    @ObservationIgnored private var before: CGFloat?

    private var screen: UIScreen? {
        UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.screen }.first
    }

    var shown: Double {
        let value = percent.map(Double.init) ?? Double(screen?.brightness ?? 1) * 100
        return min(max(value, Self.percents.lowerBound), Self.percents.upperBound)
    }

    func show(_ percent: Int?) {
        self.percent = percent
        guard let screen else { return }
        if let percent {
            before = before ?? screen.brightness
            screen.brightness = CGFloat(percent) / 100
        } else if let before {
            screen.brightness = before
            self.before = nil
        }
    }
}

/** Other apps and the lock screen never see the light chosen for the book. */
struct ReaderLit: ViewModifier {
    let light: ReaderLight
    let chosen: Int?
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content
            .onAppear { light.show(chosen) }
            .onDisappear { light.show(nil) }
            .onChange(of: chosen) { light.show(chosen) }
            .onChange(of: phase) { light.show(phase == .active ? chosen : nil) }
    }
}

struct ReaderBrightnessRow: View {
    let model: ReaderModel
    let light: ReaderLight

    var body: some View {
        let automatic = light.percent == nil
        HStack(spacing: 12) {
            Slider(value: Binding(get: { light.shown }, set: { light.show(Int($0.rounded())) }), in: ReaderLight.percents) {
                Text("Brightness")
            } minimumValueLabel: {
                Image(systemName: "sun.min")
            } maximumValueLabel: {
                Image(systemName: "sun.max")
            } onEditingChanged: { editing in
                if !editing { save() }
            }
            .accessibilityValue("\(Int(light.shown)) percent")
            Button("Auto") {
                light.show(automatic ? Int(light.shown) : nil)
                save()
            }
            .buttonStyle(.bordered)
            .tint(automatic ? Theme.ivory : Theme.muted)
            .accessibilityAddTraits(automatic ? .isSelected : [])
        }
    }

    private func save() {
        var settings = model.settings
        settings.brightness = light.percent
        model.save(settings)
    }
}
