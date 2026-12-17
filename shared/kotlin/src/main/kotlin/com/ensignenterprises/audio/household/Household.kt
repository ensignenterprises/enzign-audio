package com.ensignenterprises.audio.household

import com.ensignenterprises.audio.api.apis.DevicesApi
import com.ensignenterprises.audio.api.apis.ProfilesApi
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.Device
import com.ensignenterprises.audio.api.models.DeviceStatus
import com.ensignenterprises.audio.api.models.Pairing
import com.ensignenterprises.audio.api.models.PairingRequest
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRename
import com.ensignenterprises.audio.api.models.ProfileRequest
import com.ensignenterprises.audio.api.models.ProfileRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException

internal data class HouseholdSnapshot(
    val profiles: List<Profile> = emptyList(),
    val devices: List<Device> = emptyList(),
) {
    val pendingCount get() = devices.count(Device::isPending)

    fun devicesFor(profileId: String) = devices.filter { it.profileId == profileId }
}

internal val Device.isPending get() = status == DeviceStatus.pending

internal enum class HouseholdError(
    val message: String,
) {
    OWN_PROFILE("You can’t delete your own profile."),
    LAST_ADMIN("Keep at least one admin."),
    NAME_EXISTS("That name is already used."),
    INVITE_LIMIT("Too many open invites. Try again after one expires."),
    FAILED("Couldn’t complete the request. Try again."),
}

internal class Household(
    private val profiles: ProfilesApi,
    private val devices: DevicesApi,
) {
    private val lock = Mutex()
    private val mutableSnapshot = MutableStateFlow(HouseholdSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    suspend fun refresh() =
        lock.withLock {
            mutableSnapshot.value =
                HouseholdSnapshot(
                    profiles.listProfiles().items.sortedBy { it.displayName.lowercase() },
                    devices.listDevices().items,
                )
        }

    suspend fun refreshDevices(): List<Device> =
        lock.withLock {
            devices.listDevices().items.also { mutableSnapshot.value = snapshot.value.copy(devices = it) }
        }

    suspend fun create(
        name: String,
        role: ProfileRole,
    ): Profile =
        lock.withLock {
            profiles.createProfile(ProfileRequest(name.trim(), role)).also(::put)
        }

    suspend fun rename(
        profile: Profile,
        name: String,
    ): Profile =
        lock.withLock {
            profiles.renameProfile(profile.id, ProfileRename(name.trim())).also(::put)
        }

    suspend fun delete(profile: Profile) =
        lock.withLock {
            profiles.deleteProfile(profile.id)
            val old = snapshot.value
            mutableSnapshot.value =
                HouseholdSnapshot(
                    old.profiles.filterNot { it.id == profile.id },
                    old.devices.filterNot { it.profileId == profile.id },
                )
        }

    suspend fun approve(device: Device) =
        lock.withLock {
            devices.approveDevice(device.id)
            mutableSnapshot.value =
                snapshot.value.copy(
                    devices =
                        snapshot.value.devices.map {
                            if (it.id == device.id) it.copy(status = DeviceStatus.approved) else it
                        },
                )
        }

    suspend fun revoke(device: Device) =
        lock.withLock {
            devices.revokeDevice(device.id)
            mutableSnapshot.value = snapshot.value.copy(devices = snapshot.value.devices.filterNot { it.id == device.id })
        }

    suspend fun invite(
        profile: Profile,
        homeOnly: Boolean,
        minutes: Int,
    ): Pairing = devices.createPairing(PairingRequest(profile.displayName, homeOnly, if (homeOnly) 5 else minutes))

    private fun put(profile: Profile) {
        val updated = snapshot.value.profiles.filterNot { it.id == profile.id } + profile
        mutableSnapshot.value = snapshot.value.copy(profiles = updated.sortedBy { it.displayName.lowercase() })
    }
}

internal suspend fun <T> householdRequest(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

internal fun Throwable.householdError(): HouseholdError {
    val type =
        (this as? HttpException)
            ?.response()
            ?.errorBody()
            ?.use { body ->
                runCatching {
                    Serializer.moshi
                        .adapter(Problem::class.java)
                        .fromJson(body.string())
                        ?.type
                }.getOrNull()
            }?.substringAfterLast('/')
    return when (type) {
        "own-profile" -> HouseholdError.OWN_PROFILE
        "last-admin" -> HouseholdError.LAST_ADMIN
        "profile-name-taken" -> HouseholdError.NAME_EXISTS
        "too-many-pairings" -> HouseholdError.INVITE_LIMIT
        else -> HouseholdError.FAILED
    }
}

internal class InviteArrival(
    private val profileId: String,
    existing: List<Device>,
) {
    private val seen = existing.map(Device::id).toSet()

    fun find(devices: List<Device>): Device? = devices.firstOrNull { it.profileId == profileId && it.id !in seen }
}
