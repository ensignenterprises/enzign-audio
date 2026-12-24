package com.ensignenterprises.audio.connection

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ResponseCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val folder get() = File(temporary.root, "server")
    private var clock = 1_000_000_000_000L

    private fun client(
        server: SyntheticHttpsServer,
        limit: Long = 1 shl 20,
    ): ServerRoutes {
        val cache = ResponseCache(ResponseFolder(folder, limit)) { clock }
        val record = PairingRecord(lan = server.record)
        return ServerRoutes(record, NoTunnels, cache = cache) { error("Unexpected revocation") }
    }

    private fun ServerRoutes.get(
        path: String,
        range: String? = null,
    ): String {
        val request = Request.Builder().url(PairedOrigin.mediaUrl(path))
        range?.let { request.header("Range", it) }
        return client.newCall(request.build()).execute().use { "${it.code} ${it.body?.string()}" }
    }

    private fun cover(
        body: String,
        tag: String = "\"$body\"",
    ) = MockResponse()
        .setHeader("Content-Type", "image/jpeg")
        .setHeader("Cache-Control", "private, max-age=60")
        .setHeader("ETag", tag)
        .setBody(body)

    @Test
    fun keepsACoverUntilItIsOldAndThenAsksWhetherItChanged() {
        SyntheticHttpsServer().use { server ->
            server.enqueue(cover("first"))
            client(server).use { assertEquals("200 first", it.get(COVER)) }
            // Also after the app restarts.
            client(server).use { routes ->
                assertEquals("200 first", routes.get(COVER))
                assertEquals(1, server.requestCount)
                assertNull(server.request().getHeader("If-None-Match"))

                clock += 61_000
                server.enqueue(MockResponse().setResponseCode(304))
                assertEquals("200 first", routes.get(COVER))
                assertEquals("\"first\"", server.request().getHeader("If-None-Match"))
                assertEquals("200 first", routes.get(COVER))
                assertEquals(2, server.requestCount)

                clock += 61_000
                server.enqueue(cover("second"))
                assertEquals("200 second", routes.get(COVER))
                assertEquals("200 second", routes.get(COVER))
                assertEquals(3, server.requestCount)
            }
        }
    }

    @Test
    fun showsAnOldAnswerWithoutAConnectionButNotAfterItIsGone() {
        val server = SyntheticHttpsServer()
        client(server).use { routes ->
            server.enqueue(cover("kept"))
            routes.get(COVER)
            clock += 61_000
            // The client tries once more on a new connection.
            repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
            assertEquals("200 kept", routes.get(COVER))
            server.enqueue(MockResponse().setResponseCode(404))
            assertTrue(routes.get(COVER).startsWith("404"))
            server.close()
            assertThrows(IOException::class.java) { routes.get(COVER) }
        }
    }

    @Test
    fun keepsCoversFromAnOlderServerForADay() {
        SyntheticHttpsServer().use { server ->
            client(server).use { routes ->
                val old = cover("old").removeHeader("ETag").removeHeader("Cache-Control")
                server.enqueue(old)
                repeat(2) { assertEquals("200 old", routes.get(COVER)) }
                assertEquals(1, server.requestCount)
                clock += 25 * 60 * 60 * 1000
                server.enqueue(old)
                assertEquals("200 old", routes.get(COVER))
                server.request()
                assertNull(server.request().getHeader("If-None-Match"))
            }
        }
    }

    @Test
    fun leavesAudioRangesAndPrivateAnswersAlone() {
        SyntheticHttpsServer().use { server ->
            client(server).use { routes ->
                val audio = cover("audio").setHeader("Content-Type", "audio/flac")
                val secret = cover("secret").setHeader("Cache-Control", "no-store")
                val untagged = cover("plain").removeHeader("ETag")
                listOf(audio, secret, untagged).forEach { response ->
                    repeat(2) {
                        server.enqueue(response)
                        routes.get(COVER)
                    }
                }
                server.enqueue(cover("part").setResponseCode(206))
                assertEquals("206 part", routes.get(COVER, "bytes=0-3"))
                assertEquals(7, server.requestCount)
                assertTrue(folder.listFiles().isNullOrEmpty())
            }
        }
    }

    @Test
    fun handsOverAnswersTooLongToKeep() {
        SyntheticHttpsServer().use { server ->
            client(server).use { routes ->
                val size = 5 shl 20
                server.enqueue(cover("", "\"long\"").setBody(Buffer().write(ByteArray(size) { 'a'.code.toByte() })))
                assertEquals(size + 4, routes.get(COVER).length)
                assertTrue(folder.listFiles().isNullOrEmpty())
            }
        }
    }

    @Test
    fun dropsWhatWasShownLongestAgoAndSurvivesDamage() {
        SyntheticHttpsServer().use { server ->
            client(server, limit = 2_000).use { routes ->
                listOf("a", "b", "c").forEachIndexed { index, name ->
                    server.enqueue(cover(name.repeat(800), "\"$name\""))
                    routes.get("$COVER$name")
                    folder
                        .listFiles()
                        .orEmpty()
                        .maxBy(File::lastModified)
                        .setLastModified(clock - 3_000 + index)
                }
                assertEquals(1, folder.listFiles().orEmpty().size)
                folder
                    .listFiles()
                    .orEmpty()
                    .single()
                    .writeText("damaged")
                server.enqueue(cover("again"))
                assertEquals("200 again", routes.get(COVER + "c"))
                assertEquals("200 again", routes.get(COVER + "c"))
                assertEquals(4, server.requestCount)
            }
        }
    }

    @Test
    fun aLateAnswerDoesNotBringBackADeletedFolder() {
        val cache = ResponseCache(ResponseFolder(folder)) { clock }
        SyntheticHttpsServer().use { server ->
            ServerRoutes(PairingRecord(lan = server.record), NoTunnels, cache = cache) {}.use { routes ->
                cache.close()
                server.enqueue(cover("late"))
                assertEquals("200 late", routes.get(COVER))
                assertFalse(folder.exists())
            }
        }
    }

    private companion object {
        const val COVER = "/api/v1/library/covers/album/synthetic?size=192"
    }
}
