package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.LibraryApi
import java.io.Closeable
import java.security.MessageDigest

/**
 * A paired server, reached at home or away (ADR 0015). Use [server] for
 * library and media URLs and [client] for every request to them.
 */
internal class DeviceConnection(
    val record: PairingRecord,
    tunnels: Tunnels,
    unauthorized: (DeviceConnection) -> Unit,
) : Closeable {
    val server = PairedOrigin
    private val routes = ServerRoutes(record, tunnels) { unauthorized(this) }

    /** Names this pairing's device-local data. Home credentials keep their earlier key. */
    val libraryKey: String =
        MessageDigest
            .getInstance("SHA-256")
            .digest((record.lan?.credential ?: checkNotNull(record.remote).deviceKey).toByteArray())
            .joinToString("") { "%02x".format(it) }
    val client get() = routes.client
    val library: LibraryApi by lazy { server.api(client).createService(LibraryApi::class.java) }

    /** The device changed networks, so the next request tries home first. */
    fun networkChanged() = routes.selector.networkChanged()

    override fun close() = routes.close()
}
