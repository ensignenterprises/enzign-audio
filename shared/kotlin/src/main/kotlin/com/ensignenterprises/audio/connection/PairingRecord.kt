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

/** A tailcat pairing the server's admin has not approved yet, since [sinceMillis]. */
internal data class PendingApproval(
    val fingerprint: String,
    val sinceMillis: Long,
)

/**
 * What a pairing saves. A home-only pairing has only [lan]. A tailcat pairing
 * has [remote] and, when the server advertises a home address, [lan] too.
 * [pending] is set while the server's admin has not approved the device.
 * [onDeviceId] marks the library inside this app by its place in the saved
 * list. That record is never saved.
 */
internal data class PairingRecord(
    val lan: LANConnection? = null,
    val remote: RemoteConnection? = null,
    val pending: PendingApproval? = null,
    val onDeviceId: String? = null,
) {
    init {
        require(lan != null || remote != null)
        require(pending == null || remote != null)
        lan?.let {
            PinnedServer(it.address, it.pin)
            decodeConnectionSecret(it.credential)
        }
    }

    val approved get() = pending == null

    override fun toString() = "PairingRecord(lan=${lan != null}, remote=${remote != null}, approved=$approved)"
}

/** Version 2 of the saved record. Version 1 was a bare [LANConnection]. */
private data class StoredPairing(
    val version: Int? = null,
    val lan: LANConnection? = null,
    val remote: RemoteConnection? = null,
    val pending: PendingApproval? = null,
)

private const val RECORD_VERSION = 2
private val storedAdapter = Serializer.moshi.adapter(StoredPairing::class.java)
private val legacyAdapter = Serializer.moshi.adapter(LANConnection::class.java)

internal fun PairingRecord.encode(): String {
    val stored = StoredPairing(RECORD_VERSION, lan, remote, pending)
    return storedAdapter.toJson(stored)
}

internal fun decodePairingRecord(json: String): PairingRecord {
    val stored = requireNotNull(storedAdapter.fromJson(json))
    return when (stored.version) {
        null -> PairingRecord(lan = requireNotNull(legacyAdapter.fromJson(json)))
        RECORD_VERSION -> PairingRecord(stored.lan, stored.remote, stored.pending)
        else -> throw IllegalArgumentException("Unsupported pairing record")
    }
}
