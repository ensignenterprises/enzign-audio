package com.ensignenterprises.audio.uploads

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.connection.uploadsApi
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.InetAddress

private const val CHUNK = 64 * 1024

/** Stands in for the server's upload routes and keeps what it receives. */
private class UploadServer : Dispatcher() {
    var stored = ByteArray(0)
    var size = 0L
    var completed = false
    val offsets = mutableListOf<Long>()

    private fun upload() =
        """{"id":"u1","rootId":"music","path":"Uploads/tone.mp3","size":$size,"offset":${stored.size},""" +
            """"completed":$completed,"expiresAt":"2030-01-01T00:00:00Z"$indexed}"""

    private val indexed get() = if (completed) ""","indexed":true""" else ""

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    override fun dispatch(request: RecordedRequest): MockResponse =
        synchronized(this) {
            val path = request.path.orEmpty()
            when {
                path.endsWith("/uploads/policy") ->
                    json(
                        """{"allowed":true,"maxFileBytes":1000000,"chunkBytes":$CHUNK,"folders":[""" +
                            """{"rootId":"music","name":"Home share","kind":"music","extensions":[".mp3"]}]}""",
                    )
                request.method == "POST" && path.endsWith("/uploads") -> {
                    size = Regex("\"size\":(\\d+)").find(request.body.readUtf8())!!.groupValues[1].toLong()
                    json(upload())
                }
                request.method == "PATCH" -> {
                    offsets += request.getHeader("Upload-Offset")!!.toLong()
                    stored += request.body.readByteArray()
                    json(upload())
                }
                path.endsWith("/complete") -> {
                    completed = true
                    json(upload())
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
}

private class Tone(
    val data: ByteArray,
) : UploadSource {
    override val name = "tone.mp3"
    override val size = data.size.toLong()

    override fun open(offset: Long): InputStream {
        val start = offset.toInt()
        return ByteArrayInputStream(data, start, data.size - start)
    }
}

class UploadScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = MockWebServer()
    private val dispatcher = UploadServer()
    private lateinit var uploads: Uploads

    @Before
    fun start() {
        server.dispatcher = dispatcher
        // Cleartext is allowed only to 127.0.0.1, where the tailcat bridge listens.
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val api = uploadsApi("http://127.0.0.1:${server.port}/api/v1/", OkHttpClient())
        rule.setContent {
            val scope = rememberCoroutineScope()
            uploads = remember { Uploads(api, scope, rule.activity.cacheDir) }
            LaunchedEffect(uploads) { uploads.refresh() }
            MaterialTheme { UploadScreen(uploads) }
        }
    }

    @After
    fun stop() = server.shutdown()

    @Test
    fun showsFoldersAndSendsAFileInChunks() {
        rule.onNodeWithText("Choose files").assertIsDisplayed()
        rule.onNodeWithText("Home share").assertIsDisplayed()
        val tone = Tone(ByteArray(CHUNK * 2 + 123) { (it % 251).toByte() })
        rule.runOnUiThread {
            uploads.add(listOf(tone), UploadFolder("music", "Music", LibraryKind.music, listOf(".mp3")))
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Uploaded").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("tone.mp3").assertIsDisplayed()
        rule.onNodeWithText("Clear finished").assertIsDisplayed()
        assertTrue(dispatcher.completed)
        assertArrayEquals(tone.data, dispatcher.stored)
        assertEquals(listOf(0L, CHUNK.toLong(), 2L * CHUNK), dispatcher.offsets)
        assertEquals(1, uploads.changes)
    }

    @Test
    fun refusesAFileTheFolderDoesNotTake() {
        rule.waitUntil(10_000) { uploads.allowed }
        val book =
            object : UploadSource {
                override val name = "book.epub"
                override val size = 10L

                override fun open(offset: Long): InputStream = ByteArrayInputStream(ByteArray(10))
            }
        rule.runOnUiThread {
            uploads.add(listOf(book), UploadFolder("music", "Music", LibraryKind.music, listOf(".mp3")))
        }
        rule.onNodeWithText("This folder doesn’t take this file, or it is too large.").assertIsDisplayed()
        assertEquals(0L, dispatcher.size)
    }
}
