import UIKit

/** Up to about half a minute in the background with no sound playing, which iOS ends by itself. */
@MainActor
final class BackgroundTime {
    private var task = UIBackgroundTaskIdentifier.invalid
    private let name: String

    init(_ name: String) {
        self.name = name
    }

    func keep(_ on: Bool) {
        guard on else { return end() }
        guard task == .invalid else { return }
        task = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    private func end() {
        guard task != .invalid else { return }
        UIApplication.shared.endBackgroundTask(task)
        task = .invalid
    }
}
