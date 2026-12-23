package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.ON_DEVICE
import com.ensignenterprises.audio.connection.PairingRecord
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

internal interface CredentialStore {
    fun read(id: String): PairingRecord?

    fun write(
        id: String,
        record: PairingRecord,
    )

    fun clear(id: String)

    fun readIndex(): PairingIndex?

    fun writeIndex(index: PairingIndex)
}

internal data class SavedPairing(
    val id: String,
    val serverId: String,
    val serverLabel: String?,
    val displayName: String? = null,
    val role: ProfileRole? = null,
) {
    /** The library inside this app. It has no saved credential, profile name or role. */
    val onDevice get() = serverId == ON_DEVICE
}

internal data class PairingIndex(
    val records: List<SavedPairing> = emptyList(),
    val activeId: String? = null,
) {
    init {
        require(records.size <= MAX_SAVED_PAIRINGS)
        require(records.all { UUID.fromString(it.id).toString() == it.id })
        require(records.map(SavedPairing::id).toSet().size == records.size)
        require(activeId == null || records.any { it.id == activeId })
    }

    val active get() = records.find { it.id == activeId }
    val spansServers get() = records.distinctBy(SavedPairing::serverId).size > 1
}

internal const val MAX_SAVED_PAIRINGS = 8
internal const val LEGACY_PAIRING_ID = "home"

private val indexAdapter = Serializer.moshi.adapter(PairingIndex::class.java)

internal fun PairingIndex.encodeIndex(): String = indexAdapter.toJson(this)

internal fun decodeIndex(text: String): PairingIndex = requireNotNull(indexAdapter.fromJson(text))

internal fun PairingRecord.savedPairing(): SavedPairing {
    val identity = lan?.pin ?: checkNotNull(remote).address
    val serverId = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    return SavedPairing(UUID.randomUUID().toString(), serverId, lan?.let { URI(it.address).host })
}

internal fun SavedPairing.withProfile(profile: Profile) = copy(displayName = profile.displayName, role = profile.role)
