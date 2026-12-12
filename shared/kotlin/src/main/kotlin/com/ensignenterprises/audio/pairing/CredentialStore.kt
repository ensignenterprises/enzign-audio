package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.LANConnection

internal interface CredentialStore {
    fun read(): LANConnection?

    fun write(record: LANConnection)

    fun clear()
}
