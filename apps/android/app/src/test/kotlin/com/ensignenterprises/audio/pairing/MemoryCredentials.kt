package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord
import java.io.IOException

internal class MemoryCredentials : CredentialStore {
    var failClear = false
    private val records = mutableMapOf<String, PairingRecord>()
    private var index: PairingIndex? = null

    val record get() = records[index?.activeId ?: LEGACY_PAIRING_ID]

    override fun read(id: String) = records[id]

    override fun write(
        id: String,
        record: PairingRecord,
    ) {
        records[id] = record
    }

    override fun clear(id: String) {
        if (failClear) throw IOException("Synthetic storage failure")
        records.remove(id)
    }

    override fun readIndex() = index

    override fun writeIndex(index: PairingIndex) {
        this.index = index
    }
}

internal suspend inline fun <reified T : Exception> suspendFailure(block: () -> Unit): T {
    try {
        block()
    } catch (error: Exception) {
        if (error is T) return error
        throw error
    }
    error("Expected ${T::class.java.simpleName}")
}
