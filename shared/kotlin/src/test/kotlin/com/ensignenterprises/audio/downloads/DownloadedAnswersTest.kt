package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.playback.CleanVoices
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** With the server gone, every answer here comes from the device. */
class DownloadedAnswersTest {
    @get:Rule val files = TemporaryFolder()

    private lateinit var folder: DownloadFolder
    private lateinit var client: OkHttpClient

    @Before
    fun saveATrack() {
        folder = DownloadFolder(files.root)
        folder.audio("t").apply { parentFile?.mkdirs() }.writeText("0123456789")
        val track = SavedTrack("t", "Song", "$TRACK?formats=mp4:aac", SavedState.DONE, 10, "audio/mp4", "\"v1\"")
        val waiting = SavedTrack("w", "Other", "/api/v1/media/tracks/w")
        val album = SavedCollection(SavedKind.ALBUM, "a", "Album", null, listOf("t", "w"))
        folder.save(SavedLibrary(listOf(album), mapOf("t" to track, "w" to waiting)))
        client =
            OkHttpClient
                .Builder()
                .addInterceptor(DownloadedAnswers(folder))
                .addInterceptor { throw IOException("offline") }
                .build()
    }

    @Test
    fun answersRangesLikeTheServer() {
        ask("bytes=2-4").use {
            assertEquals(206, it.code)
            assertEquals("bytes 2-4/10", it.header("Content-Range"))
            assertEquals("234", it.body?.string())
        }
        ask("bytes=7-").use { assertEquals("789", it.body?.string()) }
        ask("bytes=-2").use { assertEquals("89", it.body?.string()) }
        ask("bytes=8-99").use { assertEquals("bytes 8-9/10", it.header("Content-Range")) }
        for (beyond in listOf("bytes=10-", "bytes=-0")) {
            ask(beyond).use {
                assertEquals(416, it.code)
                assertEquals("bytes */10", it.header("Content-Range"))
            }
        }
        // Several ranges, or nonsense, get the whole file.
        for (other in listOf(null, "bytes=0-1,3-4", "bytes=5-2", "bytes=-", "lines=1-2")) {
            ask(other).use {
                assertEquals(200, it.code)
                assertEquals("0123456789", it.body?.string())
            }
        }
    }

    @Test
    fun givesTheWholeFileWhenThePlayerStartedAnotherVersion() {
        ask("bytes=2-4", ifRange = "\"v1\"").use { assertEquals(206, it.code) }
        ask("bytes=2-4", ifRange = "\"v0\"").use { assertEquals(200, it.code) }
    }

    @Test
    fun answersAFormatQueryAndHead() {
        ask(null, "/api/v1/media/tracks/t?formats=mp4:aac").use { assertEquals("\"v1\"", it.header("ETag")) }
        val head = Request.Builder().url(PairedOrigin.mediaUrl("/api/v1/media/tracks/t")).head().build()
        client.newCall(head).execute().use {
            assertEquals("10", it.header("Content-Length"))
            assertEquals("", it.body?.string())
        }
    }

    /** The player asks for a conversion after it failed to play the file that is saved. */
    @Test
    fun asksTheServerToConvertASavedOriginal() {
        val track = SavedTrack("t", "Song", TRACK, SavedState.DONE, 10, "audio/flac", "\"v1\"")
        folder.save(SavedLibrary(tracks = mapOf("t" to track)))
        ask(null, TRACK).use { assertEquals("0123456789", it.body?.string()) }
        assertThrows(IOException::class.java) { ask(null, "$TRACK?formats=mp4:aac").close() }
        assertFalse(DownloadedAnswers(folder).plays(PairedOrigin.mediaUrl("$TRACK?formats=mp4:aac")))
    }

    @Test
    fun leavesEverythingElseToTheServer() {
        for (path in listOf(
            "/api/v1/media/tracks/w",
            "/api/v1/media/tracks/other",
            "/api/v1/media/tracks/t?voice=clean",
            "/api/v1/media/tracks/t/voice",
            "/api/v1/library/albums",
        )) {
            assertThrows(path, IOException::class.java) { ask(null, path).close() }
        }
    }

    @Test
    fun aFailedCleanVoiceCanReopenOnlyACompleteOriginal() {
        val answers = DownloadedAnswers(folder)

        fun fallback(path: String) = CleanVoices.downloadedOriginal(PairedOrigin.mediaUrl(path), answers::plays)

        val path = "/api/v1/media/tracks/t?formats=mp4:aac"
        val clean = "$path&voice=clean"
        assertThrows(IOException::class.java) { ask(null, clean).close() }
        val original = checkNotNull(fallback(clean))
        assertEquals(PairedOrigin.mediaUrl(path), original)
        val request = Request.Builder().url(original).build()
        client.newCall(request).execute().use { assertEquals("0123456789", it.body?.string()) }
        assertNull(fallback(path))
        assertNull(fallback("/api/v1/media/tracks/w?voice=clean"))
        folder.audio("t").writeText("short")
        assertNull(fallback(clean))
    }

    @Test
    fun knowsWhatPlaysFromADownload() {
        val answers = DownloadedAnswers(folder)

        fun plays(path: String) = answers.plays(PairedOrigin.mediaUrl(path))
        assertTrue(plays("/api/v1/media/tracks/t?formats=mp4:aac"))
        // These come from the server, so the audio cache has to keep them.
        assertFalse(plays("/api/v1/media/tracks/t?voice=clean"))
        assertFalse(plays("/api/v1/media/tracks/w"))
        folder.audio("t").delete()
        assertFalse(plays("/api/v1/media/tracks/t"))
    }

    private fun ask(
        range: String?,
        path: String = "/api/v1/media/tracks/t",
        ifRange: String? = null,
    ): Response {
        val request = Request.Builder().url(PairedOrigin.mediaUrl(path))
        range?.let { request.header("Range", it) }
        ifRange?.let { request.header("If-Range", it) }
        return client.newCall(request.build()).execute()
    }
}

private const val TRACK = "/api/v1/media/tracks/t"
