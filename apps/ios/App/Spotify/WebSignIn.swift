import AuthenticationServices
import UIKit

/**
 * Opens a provider's sign-in page in the system's authentication browser and waits for
 * it to send the user back to a custom scheme. The callback reaches only the session
 * that asked for it: the scheme isn't registered in Info.plist, so no other app or link
 * can deliver one.
 *
 * The session shares Safari's cookies (not ephemeral), so someone already signed in to
 * the provider in Safari only has to approve. The answer is still bound to this attempt
 * by its state and PKCE verifier, which never leave the app.
 */
@MainActor
enum WebSignIn {
    enum Outcome {
        case callback(URL)
        case cancelled
        case failed
    }

    private final class Presenter: NSObject, ASWebAuthenticationPresentationContextProviding {
        let anchor: ASPresentationAnchor

        init(anchor: ASPresentationAnchor) {
            self.anchor = anchor
        }

        func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
            anchor
        }
    }

    /** The session being shown, kept alive until it answers. */
    private static var current: (ASWebAuthenticationSession, Presenter)?

    static func run(url: URL, callbackScheme: String) async -> Outcome {
        guard current == nil, let window = keyWindow() else { return .failed }
        let presenter = Presenter(anchor: window)
        return await withCheckedContinuation { continuation in
            var answered = false
            let finish: (Outcome) -> Void = { outcome in
                guard !answered else { return }
                answered = true
                current = nil
                continuation.resume(returning: outcome)
            }
            let handler: (URL?, Error?) -> Void = { url, error in
                let outcome: Outcome
                if let url {
                    outcome = .callback(url)
                } else if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
                    outcome = .cancelled
                } else {
                    outcome = .failed
                }
                Task { @MainActor in finish(outcome) }
            }
            let session: ASWebAuthenticationSession
            if #available(iOS 17.4, *) {
                session = ASWebAuthenticationSession(url: url, callback: .customScheme(callbackScheme), completionHandler: handler)
            } else {
                session = ASWebAuthenticationSession(url: url, callbackURLScheme: callbackScheme, completionHandler: handler)
            }
            session.presentationContextProvider = presenter
            session.prefersEphemeralWebBrowserSession = false
            current = (session, presenter)
            if !session.start() { finish(.failed) }
        }
    }

    private static func keyWindow() -> UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let active = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return active?.keyWindow ?? active?.windows.first
    }
}
