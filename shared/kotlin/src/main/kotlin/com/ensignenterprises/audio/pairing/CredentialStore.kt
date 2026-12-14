package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord

internal interface CredentialStore {
    fun read(): PairingRecord?

    fun write(record: PairingRecord)

    fun clear()
}
