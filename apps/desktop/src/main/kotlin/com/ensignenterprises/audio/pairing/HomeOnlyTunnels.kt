package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.Tunnel
import com.ensignenterprises.audio.connection.Tunnels
import java.io.IOException

/** Desktop pairs on the home network only until the transport has a desktop build. */
internal object HomeOnlyTunnels : Tunnels {
    override fun newDeviceKey(): String = throw UnsupportedOperationException("Desktop pairs at home only")

    override fun checkAddress(address: String) = throw IllegalArgumentException("Desktop pairs at home only")

    override fun open(address: String, deviceKey: String): Tunnel = throw IOException("Desktop pairs at home only")
}
