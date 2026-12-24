import Foundation

/** This copy of the app. iOS apps can't update themselves, so TestFlight or the App Store does it (ADR 0027). */
enum AppRelease {
    static var version: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(version) (\(build))"
    }

    /** Opens TestFlight, for a copy that came from there. */
    static var testFlight: URL? {
        Bundle.main.appStoreReceiptURL?.lastPathComponent == "sandboxReceipt" ? URL(string: "itms-beta://") : nil
    }
}
