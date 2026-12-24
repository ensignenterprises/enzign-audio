package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.AwayQuality
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.FakeTunnels
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.OriginalOnly
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.RemoteConnection
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.progress.MemoryPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AwayQualityTest {
    private val quality = AwayQuality(AndroidPreferences(MemoryPreferences()))

    private fun DeviceConnection.get(
        path: String,
        mark: OriginalOnly? = null,
    ) {
        val request = Request.Builder().url(server.mediaUrl(path)).tag(OriginalOnly::class.java, mark)
        client.newCall(request.build()).execute().close()
    }

    @Test
    fun asksForSmallerCopiesOnlyAwayFromHome() =
        FakeTunnels().use { tunnels ->
            val record = PairingRecord(remote = RemoteConnection("tcMAIN", "privkey:fixture"))
            DeviceConnection(record, tunnels, quality = quality) { error("Unexpected revocation") }.use { connection ->
                repeat(6) { tunnels.server.enqueue(MockResponse()) }
                assertTrue(connection.savesData)
                connection.get("/api/v1/media/tracks/one?formats=mp4:aac")
                connection.get("/api/v1/library/albums")
                runBlocking { connection.library.prewarmTrack("two") }
                connection.get("/api/v1/media/tracks/download", OriginalOnly)
                quality.choose(savesData = false)
                assertFalse(connection.savesData)
                connection.get("/api/v1/media/tracks/one")
                val asked =
                    List(5) {
                        tunnels.server
                            .takeRequest()
                            .path
                            ?.removePrefix("/secret")
                    }
                assertEquals(
                    listOf(
                        "/api/v1/media/tracks/one?formats=mp4:aac&quality=high",
                        "/api/v1/library/albums",
                        "/api/v1/library/prewarm/two?quality=high",
                        "/api/v1/media/tracks/download",
                        "/api/v1/media/tracks/one",
                    ),
                    asked,
                )
            }
        }

    @Test
    fun homeAlwaysPlaysTheOriginal() =
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels, quality = quality) {}.use { connection ->
                server.enqueue(MockResponse())
                connection.get("/api/v1/media/tracks/one")
                assertEquals("/api/v1/media/tracks/one", server.request().path)
                assertFalse(connection.savesData)
            }
        }
}
