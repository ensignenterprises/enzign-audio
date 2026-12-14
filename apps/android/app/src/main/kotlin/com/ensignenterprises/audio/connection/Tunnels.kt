package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.transport.Transport
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.Closeable
import java.io.IOException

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

/** The Go bridge in transport/, bound through gomobile. */
internal object TailcatTunnels : Tunnels {
    override fun newDeviceKey(): String = Transport.newDeviceKey()

    @Suppress("TooGenericExceptionCaught") // gomobile reports Go errors as Exception
    override fun checkAddress(address: String) {
        try {
            Transport.checkAddress(address)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid server address", error)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun open(
        address: String,
        deviceKey: String,
    ): Tunnel {
        val bridge =
            try {
                Transport.start(address, deviceKey)
            } catch (error: Exception) {
                throw IOException("Could not start the tunnel", error)
            }
        val base = bridge.baseURL().toHttpUrl()
        check(base.scheme == "http" && base.host == "127.0.0.1" && base.encodedPath.endsWith("/"))
        return object : Tunnel {
            override val baseUrl = base

            override fun close() {
                try {
                    bridge.close()
                } catch (error: Exception) {
                    throw IOException("Could not close the tunnel", error)
                }
            }
        }
    }
}
