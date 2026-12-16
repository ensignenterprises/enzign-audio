import EnzignAPI
import Foundation
import Observation

public typealias HouseholdProfile = Components.Schemas.Profile
public typealias HouseholdDevice = Components.Schemas.Device

/** The profiles and device approvals for one admin connection. */
@MainActor
@Observable
public final class HouseholdModel {
    public private(set) var profiles: [HouseholdProfile] = []
    public private(set) var devices: [HouseholdDevice] = []

    private let client: Client
    @ObservationIgnored private var deviceRequest = 0
    @ObservationIgnored private var profileRequest = 0

    public init(client: Client) {
        self.client = client
    }

    public var pendingCount: Int { devices.filter { $0.status == .pending }.count }

    public func devices(for profileID: String) -> [HouseholdDevice] {
        devices.filter { $0.profileId == profileID }
    }

    public func arrivals(for profileID: String, after baseline: Set<String>) -> [HouseholdDevice] {
        devices(for: profileID).filter { !baseline.contains($0.id) }
    }

    public func refreshProfiles() async throws {
        profileRequest += 1
        let request = profileRequest
        let result = try await client.listProfiles().ok.body.json.items
        if request == profileRequest, !Task.isCancelled { profiles = result }
    }

    @discardableResult
    public func refreshDevices() async throws -> [HouseholdDevice] {
        deviceRequest += 1
        let request = deviceRequest
        let result = try await client.listDevices().ok.body.json.items
        if request == deviceRequest, !Task.isCancelled { devices = result }
        return result
    }

    public func createProfile(name: String, role: Components.Schemas.ProfileRole) async throws -> HouseholdProfile {
        let profile = try await client.createProfile(body: .json(.init(displayName: name, role: role))).created.body.json
        update(profile)
        return profile
    }

    public func renameProfile(_ id: String, name: String) async throws {
        let profile = try await client.renameProfile(path: .init(profileId: id), body: .json(.init(displayName: name))).ok.body.json
        update(profile)
    }

    public func deleteProfile(_ id: String) async throws {
        _ = try await client.deleteProfile(path: .init(profileId: id)).noContent
        profileRequest += 1
        deviceRequest += 1
        profiles.removeAll { $0.id == id }
        devices.removeAll { $0.profileId == id }
    }

    public func approveDevice(_ id: String) async throws {
        _ = try await client.approveDevice(path: .init(deviceId: id)).noContent
        deviceRequest += 1
        if let offset = devices.firstIndex(where: { $0.id == id }) { devices[offset].status = .approved }
    }

    public func revokeDevice(_ id: String) async throws {
        _ = try await client.revokeDevice(path: .init(deviceId: id)).noContent
        deviceRequest += 1
        devices.removeAll { $0.id == id }
    }

    public func createInvite(
        for profileName: String, options: InviteOptions
    ) async throws -> Components.Schemas.Pairing {
        try await client.createPairing(body: .json(options.request(for: profileName))).created.body.json
    }

    private func update(_ profile: HouseholdProfile) {
        profileRequest += 1
        if let offset = profiles.firstIndex(where: { $0.id == profile.id }) { profiles[offset] = profile }
        else { profiles.append(profile) }
    }

    public static func message(for error: Error, fallback: String) -> String {
        let problem = error.serverStatusError
        return switch problem?.problemType?.split(separator: "/").last {
        case "own-profile": "Use another admin device to delete this profile."
        case "last-admin": "Keep at least one admin profile."
        case "too-many-pairings": "Too many active invites. Try again when one expires."
        default: problem?.detail ?? fallback
        }
    }
}
