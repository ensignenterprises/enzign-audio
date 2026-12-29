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
        let size = CGSize(width: 393, height: height)
        // iOS draws only windows that belong to the running app's scene.
        let window = UIWindow(windowScene: try scene())
        window.frame = CGRect(origin: .zero, size: size)
        window.windowLevel = .alert
        window.rootViewController = UIHostingController(rootView: view().preferredColorScheme(.dark))
        window.makeKeyAndVisible()
        window.layoutIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(wait))
        let image = UIGraphicsImageRenderer(size: size).image { _ in
            XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
        }
        window.isHidden = true
        guard let folder = ProcessInfo.processInfo.environment["ENZIGN_SCENES"] else { return image }
        try FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: folder).appendingPathComponent("\(name).png"))
        return image
    }
}
