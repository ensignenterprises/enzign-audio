import SwiftUI
import XCTest

/** Draws real views. CI keeps the pictures, since most contributors have no Mac to look at them on. */
@MainActor
class SceneTestCase: XCTestCase {
    func scene() throws -> UIWindowScene {
        let deadline = Date().addingTimeInterval(20)
        while Date() < deadline {
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            if let active = scenes.first(where: { $0.activationState == .foregroundActive }) { return active }
            RunLoop.main.run(until: Date().addingTimeInterval(0.1))
        }
        return try XCTUnwrap(nil, "The app has no active scene")
    }

    @discardableResult
    func draw(_ name: String, height: CGFloat = 760, wait: TimeInterval = 0.5, @ViewBuilder _ view: () -> some View) throws -> UIImage {
        let window = try show(view(), height: height)
        RunLoop.main.run(until: Date().addingTimeInterval(wait))
        return try picture(of: window, name)
    }

    /** For async tests. Running the run loop there blocks the main actor, so a view's own tasks would never finish. */
    @discardableResult
    func drawLoaded(_ name: String, height: CGFloat = 760, wait: Duration = .seconds(2),
                    until loaded: () -> Bool = { false }, @ViewBuilder _ view: () -> some View) async throws -> UIImage {
        let window = try show(view(), height: height), deadline = ContinuousClock.now + wait
        while !loaded(), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(50)) }
        // One more moment to draw what was loaded.
        try await Task.sleep(for: .milliseconds(300))
        return try picture(of: window, name)
    }

    private func show(_ view: some View, height: CGFloat) throws -> UIWindow {
        // iOS draws only windows that belong to the running app's scene.
        let window = UIWindow(windowScene: try scene())
        window.frame = CGRect(x: 0, y: 0, width: 393, height: height)
        window.windowLevel = .alert
        window.rootViewController = UIHostingController(rootView: view.preferredColorScheme(.dark))
        window.makeKeyAndVisible()
        window.layoutIfNeeded()
        return window
    }

    private func picture(of window: UIWindow, _ name: String) throws -> UIImage {
        let image = UIGraphicsImageRenderer(size: window.bounds.size).image { _ in
            XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
        }
        window.isHidden = true
        guard let folder = ProcessInfo.processInfo.environment["ENZIGN_SCENES"] else { return image }
        try FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: folder).appendingPathComponent("\(name).png"))
        return image
    }
}
