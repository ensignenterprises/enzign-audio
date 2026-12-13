package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LANConnection

/** The tailcat side of a pairing: the server's main address and this device's key. */
internal data class RemoteConnection(
    val address: String,
    val deviceKey: String,
) {
    override fun toString() = "RemoteConnection(<secret>)"
}

/**
 * What a pairing saves. A home-only pairing has only [lan]. A tailcat pairing
 * has [remote] and, when the server advertises a home address, [lan] too.
 * [pendingFingerprint] is set while the server's admin has not approved the device.
 */
internal data class PairingRecord(
    val lan: LANConnection? = null,
    val remote: RemoteConnection? = null,
    val pendingFingerprint: String? = null,
) {
    init {
        require(lan != null || remote != null)
        require(pendingFingerprint == null || remote != null)
        lan?.let {
            PinnedServer(it.address, it.pin)
            decodeConnectionSecret(it.credential)
        }
    }

    val approved get() = pendingFingerprint == null

    override fun toString() = "PairingRecord(lan=${lan != null}, remote=${remote != null}, approved=$approved)"
}

/** Version 2 of the saved record. Version 1 was a bare [LANConnection]. */
private data class StoredPairing(
    val version: Int? = null,
    val lan: LANConnection? = null,
    val remote: RemoteConnection? = null,
    val pendingFingerprint: String? = null,
)

private const val RECORD_VERSION = 2
private val storedAdapter = Serializer.moshi.adapter(StoredPairing::class.java)
private val legacyAdapter = Serializer.moshi.adapter(LANConnection::class.java)

internal fun PairingRecord.encode(): String {
    val stored = StoredPairing(RECORD_VERSION, lan, remote, pendingFingerprint)
    return storedAdapter.toJson(stored)
}

internal fun decodePairingRecord(json: String): PairingRecord {
    val stored = requireNotNull(storedAdapter.fromJson(json))
    return when (stored.version) {
        null -> PairingRecord(lan = requireNotNull(legacyAdapter.fromJson(json)))
        RECORD_VERSION -> PairingRecord(stored.lan, stored.remote, stored.pendingFingerprint)
        else -> throw IllegalArgumentException("Unsupported pairing record")
    }
}
