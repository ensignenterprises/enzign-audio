package com.ensignenterprises.audio.connection

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException

class PlaybackTransportTest {
    @Test
    fun originalAudioAndSeekRangesUseThePairedTransport() {
        SyntheticHttpsServer().use { server ->
            val connection = homeConnection(server)
            val media = connection.server.mediaUrl("/api/v1/media/fixture-track?variant=original")
            val fixture = File(requireNotNull(System.getProperty("enzign.fixture.wav"))).readBytes()
            val seekOffset = 8192
            val tail = fixture.copyOfRange(seekOffset, fixture.size)
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "audio/wav")
                    .setHeader("Accept-Ranges", "bytes")
                    .setBody(Buffer().write(fixture)),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $seekOffset-${fixture.lastIndex}/${fixture.size}")
                    .setBody(Buffer().write(tail)),
            )

            val request = Request.Builder().url(media).build()
            connection.client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertArrayEquals(fixture, response.body?.bytes())
            }
            val started = server.request()
            assertEquals("/api/v1/media/fixture-track?variant=original", started.path)
            assertEquals("Bearer ${server.credential}", started.getHeader("Authorization"))

            val seek = request.newBuilder().header("Range", "bytes=$seekOffset-").build()
            connection.client.newCall(seek).execute().use { response ->
                assertEquals(206, response.code)
                assertArrayEquals(tail, response.body?.bytes())
            }
            val sought = server.request()
            assertEquals("bytes=$seekOffset-", sought.getHeader("Range"))
            assertEquals("Bearer ${server.credential}", sought.getHeader("Authorization"))
        }
    }

    @Test
    fun mediaRedirectAndOffOriginUrlNeverReceiveCredentials() {
        SyntheticHttpsServer().use { server ->
            SyntheticHttpsServer().use { other ->
                val connection = homeConnection(server)
                val redirected = "${other.address}/audio"
                assertThrows(IllegalArgumentException::class.java) { connection.server.mediaUrl(redirected) }
                assertThrows(IllegalArgumentException::class.java) { connection.server.mediaUrl("//127.0.0.1/audio") }
                assertThrows(IOException::class.java) {
                    connection.client
                        .newCall(Request.Builder().url(redirected).build())
                        .execute()
                        .close()
                }

                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", redirected))
                val media = connection.server.mediaUrl("/api/v1/media/fixture-track")
                connection.client.newCall(Request.Builder().url(media).build()).execute().use { response ->
                    assertEquals(302, response.code)
                }
                assertEquals(0, other.requestCount)
            }
        }
    }
}

private fun homeConnection(server: SyntheticHttpsServer) =
    DeviceConnection(PairingRecord(lan = server.record), NoTunnels) { error("Unexpected revocation") }
