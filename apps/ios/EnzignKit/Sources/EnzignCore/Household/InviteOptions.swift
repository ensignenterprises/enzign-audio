import EnzignAPI
import Foundation

public enum InviteValidity: Int, CaseIterable, Sendable {
    case fiveMinutes = 5
    case oneHour = 60
    case oneDay = 1440
}

public struct InviteOptions: Equatable, Sendable {
    public var homeOnly = false
    public var validity = InviteValidity.fiveMinutes

    public init() {}

    public func request(for profileName: String) -> Components.Schemas.PairingRequest {
        .init(profileName: profileName, homeOnly: homeOnly, validMinutes: homeOnly ? 5 : validity.rawValue)
    }

    public static func secondsRemaining(until expiry: Date, now: Date) -> Int {
        Int(max(0, expiry.timeIntervalSince(now).rounded(.up)))
    }
}
