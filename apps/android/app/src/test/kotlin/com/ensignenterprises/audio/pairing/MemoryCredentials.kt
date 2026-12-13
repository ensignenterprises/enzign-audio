package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord
import java.io.IOException

internal class MemoryCredentials : CredentialStore {
    var failClear = false
    var record: PairingRecord? = null
        private set

    override fun read() = record

    override fun write(record: PairingRecord) {
        this.record = record
    }

    override fun clear() {
        if (failClear) throw IOException("Synthetic storage failure")
        record = null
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
