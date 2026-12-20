package com.ensignenterprises.audio.connection

import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

class ServerRoutesReconnectTest {
    @Test
    fun mediaReusesHealthyTunnelAndReopensAfterNetworkChangeAnd502() {
        FakeTunnels().use { tunnels ->
            connection(tunnels).use { connection ->
                mediaStatus(connection, tunnels, 200)
                mediaStatus(connection, tunnels, 206)
                assertEquals(1, tunnels.opened.size)

                connection.networkChanged()
                assertEquals(1, tunnels.closed.size)
                mediaStatus(connection, tunnels, 502)
                assertEquals(2, tunnels.closed.size)
                mediaStatus(connection, tunnels, 206)
                assertEquals(3, tunnels.opened.size)
            }
        }
    }

    @Test
    fun mediaReadFailureDropsTunnel() {
        FakeTunnels().use { tunnels ->
            connection(tunnels).use { connection ->
                tunnels.server.enqueue(
                    MockResponse()
                        .setBody("synthetic audio".repeat(1024))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
                )
                connection.client.newCall(mediaRequest(connection)).execute().use { response ->
                    assertThrows(IOException::class.java) { checkNotNull(response.body).bytes() }
                }
                assertEquals(1, tunnels.closed.size)
                mediaStatus(connection, tunnels, 206)
                assertEquals(2, tunnels.opened.size)
            }
        }
    }

    @Test
    fun interruptedMediaReadKeepsHealthyTunnel() {
        FakeTunnels().use { tunnels ->
            connection(tunnels).use { connection ->
                tunnels.server.enqueue(MockResponse().setBody("synthetic audio").setBodyDelay(1, TimeUnit.SECONDS))
                connection.client.newCall(mediaRequest(connection)).execute().use { response ->
                    assertInterruptedRead(checkNotNull(response.body))
                }
                assertEquals(0, tunnels.closed.size)
                mediaStatus(connection, tunnels, 206)
                assertEquals(1, tunnels.opened.size)
            }
        }
    }

    @Test
    fun repeatedBridgeFailuresBackOffUntilNetworkChanges() {
        FakeTunnels().use { tunnels ->
            connection(tunnels).use { connection ->
                repeat(2) { mediaStatus(connection, tunnels, 502) }
                assertThrows(IOException::class.java) {
                    val call = connection.client.newCall(mediaRequest(connection))
                    call.execute().close()
                }
                assertEquals(2, tunnels.opened.size)
                connection.networkChanged()
                mediaStatus(connection, tunnels, 206)
                assertEquals(3, tunnels.opened.size)
            }
        }
    }

    private fun assertInterruptedRead(body: ResponseBody) {
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedIOException::class.java) { body.bytes() }
        } finally {
            Thread.interrupted()
        }
    }

    private fun connection(tunnels: FakeTunnels) =
        DeviceConnection(PairingRecord(remote = RemoteConnection("tc-server", "key")), tunnels) {
            error("Unexpected revocation")
        }

    private fun mediaRequest(connection: DeviceConnection) =
        Request.Builder().url(connection.server.mediaUrl("/api/v1/media/fixture-track")).build()

    private fun mediaStatus(
        connection: DeviceConnection,
        tunnels: FakeTunnels,
        status: Int,
    ) {
        tunnels.server.enqueue(MockResponse().setResponseCode(status))
        val call = connection.client.newCall(mediaRequest(connection))
        call.execute().use { assertEquals(status, it.code) }
    }
}
