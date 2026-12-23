public enum PairingState {
    case restoring
    case unpaired(LostConnection?)
    case awaitingApproval(DeviceConnection, fingerprint: String)
    case connected(DeviceConnection)
}

public enum LostConnection: Equatable, Sendable {
    case revoked
    case storage
    case notApproved
    case onDevice
}

public enum PairingFailure: Error, Equatable {
    case invalidCode
    case rejected(String?)
    case certificate
    case unavailable
    case storage
    case limit
    case busy
    case screenLockRequired
    case authenticationFailed
    case cancelled
    case onDevice
}
