package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LANConnection

internal class DeviceConnection(
    record: LANConnection,
    unauthorized: (DeviceConnection) -> Unit,
) {
    val server = PinnedServer(record.address, record.pin)
    private val credential = record.credential.also { decodeConnectionSecret(it) }
    val client by lazy { server.client(credential) { unauthorized(this) } }
    val library: LibraryApi by lazy { server.api(client).createService(LibraryApi::class.java) }
}
