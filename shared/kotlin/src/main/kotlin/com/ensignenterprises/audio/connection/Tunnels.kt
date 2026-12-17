package com.ensignenterprises.audio.connection

import okhttp3.HttpUrl
import java.io.Closeable

/** A running loopback bridge to one tailcat server (ADR 0015). */
internal interface Tunnel : Closeable {
    /** The bridge's loopback origin and secret prefix, ending in a slash. */
    val baseUrl: HttpUrl
}

/** Opens tailcat tunnels. Tests substitute a loopback HTTP server. */
internal interface Tunnels {
    fun newDeviceKey(): String

    /** Throws [IllegalArgumentException] unless [address] is a usable tailcat address. */
    fun checkAddress(address: String)

    fun open(
        address: String,
        deviceKey: String,
    ): Tunnel
}
