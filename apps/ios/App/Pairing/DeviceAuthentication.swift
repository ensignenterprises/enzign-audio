import EnzignCore
import Foundation
import LocalAuthentication

struct DeviceAuthentication: AdminAuthenticating {
    func authenticate() async throws(PairingFailure) {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            if error?.code == LAError.Code.passcodeNotSet.rawValue { throw .screenLockRequired }
            throw .authenticationFailed
        }
        do {
            guard try await context.evaluatePolicy(
                .deviceOwnerAuthentication, localizedReason: "Unlock this admin profile."
            ) else { throw PairingFailure.authenticationFailed }
        } catch let error as LAError {
            switch error.code {
            case .passcodeNotSet: throw .screenLockRequired
            case .userCancel, .systemCancel, .appCancel: throw .cancelled
            default: throw .authenticationFailed
            }
        } catch {
            throw .authenticationFailed
        }
    }
}
