package com.ensignenterprises.audio.connection

import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockWebServer
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Stands in for the Go bridge: a loopback HTTP server under a secret prefix,
 * as transport/bridge serves it. Every address starting with "tc" is valid.
 */
internal class FakeTunnels :
    Tunnels,
    Closeable {
    val server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
    val opened = CopyOnWriteArrayList<Pair<String, String>>()
    val closed = CopyOnWriteArrayList<String>()
    private var keys = 0

    override fun newDeviceKey() = "privkey:synthetic-${++keys}"

    override fun checkAddress(address: String) {
        require(address.startsWith("tc"))
    }

    override fun open(
        address: String,
        deviceKey: String,
    ): Tunnel {
        checkAddress(address)
        opened += address to deviceKey
        return object : Tunnel {
            override val baseUrl: HttpUrl = server.url("/secret/")

            override fun close() {
                closed += address
            }
        }
    }

    override fun close() = server.close()
}
