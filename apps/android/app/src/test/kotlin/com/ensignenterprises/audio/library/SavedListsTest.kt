package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class SavedListsTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val server = SyntheticHttpsServer()

    /** The synthetic library: album titles, which are song titles too. */
    @Volatile private var titles = List(150) { "Title %03d".format(it) }

    @Volatile private var up = true

    @Volatile private var gone = false

    @Volatile private var slow = false

    /** Whether the server is from before large pages. */
    @Volatile private var old = true
    private val answers = CopyOnWriteArrayList<Int>()

    @Before
    fun serve() =
        server.dispatch(
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when {
                        !up -> MockResponse().setResponseCode(503)
                        gone -> MockResponse().setResponseCode(404)
                        slow -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        else -> list(request)
                    }

                private fun list(request: RecordedRequest): MockResponse {
                    val url = checkNotNull(request.requestUrl)
                    val size = if (!old && url.queryParameter("bulk") == "true") 1000 else 100
                    val after = url.queryParameter("after")
                    val body = if (url.encodedPath.endsWith("/music")) songs(after, size) else albums()
                    val tag = "W/\"${body.hashCode()}\""
                    val same = request.getHeader("If-None-Match") == tag
                    answers += if (same) 304 else 200
                    val response =
                        MockResponse()
                            .setHeader("Content-Type", "application/json")
                            .setHeader("Cache-Control", "private, no-cache")
                            .setHeader("ETag", tag)
                    return if (same) response.setResponseCode(304) else response.setBody(body)
                }
            },
        )

    @After
    fun close() = server.close()

    private fun albums(): String {
        val items =
            titles.take(2).joinToString {
                """{"id":"$it","title":"$it","trackCount":1,"hasCover":false}"""
            }
        return """{"items":[$items]}"""
    }

    private fun songs(
        after: String?,
        size: Int,
    ): String {
        val from = after?.let { titles.indexOf(it) + 1 } ?: 0
        val page = titles.drop(from).take(size)
        val items =
            page.joinToString {
                """{"rootId":"root","folders":[],"track":{"id":"$it","mediaUrl":"/$it","title":"$it",
                    "durationMs":1000,"codec":"mp3","hasCover":false,"chapters":[]}}"""
            }
        val next = if (from + page.size < titles.size) ""","nextAfter":"${page.last()}"""" else ""
        return """{"items":[$items]$next}"""
    }

    private fun connection(folder: File? = temporary.root) =
        DeviceConnection(PairingRecord(lan = server.record), NoTunnels, cacheFolder = folder) {
            error("Unexpected revocation")
        }

    private fun DeviceConnection.shownAlbums(): Pair<Boolean, List<List<String>>> {
        val shown = mutableListOf<List<String>>()
        val loaded =
            runBlocking {
                savedFirst({ library -> library.listLibraryAlbums().items.map { it.title } }) { shown += it }
            }
        return loaded to shown
    }

    @Test
    fun showsTheLastVisitAndThenOnlyWhatChanged() {
        val first = listOf("Title 000", "Title 001")
        connection().use { assertEquals(true to listOf(first), it.shownAlbums()) }
        connection().use { assertEquals(true to listOf(first), it.shownAlbums()) }
        assertEquals(listOf(200, 304), answers)
        titles = listOf("New", "Title 000")
        connection().use { assertEquals(true to listOf(first, titles), it.shownAlbums()) }
        up = false
        connection().use { assertEquals(true to listOf(titles), it.shownAlbums()) }
        // Nothing was kept here, as in the library inside the app.
        connection(folder = null).use { assertEquals(false to emptyList<List<String>>(), it.shownAlbums()) }
    }

    @Test
    fun aTabShowsEverySongAgainWithoutLoading() =
        runBlocking {
            connection().use { connection ->
                val list = SongLists(connection).of(spoken = false)
                list.refresh(0)
                assertEquals(titles, list.songs.map { it.track.title })
                assertTrue(list.complete)
                list.refresh(0)
                assertEquals(listOf(200, 200), answers)
                titles = titles.drop(1)
                list.refresh(1)
                assertEquals(titles, list.songs.map { it.track.title })
            }
        }

    @Test
    fun aLongListLoadsInFewRequests() =
        runBlocking {
            old = false
            titles = List(1050) { "Title %04d".format(it) }
            repeat(2) {
                connection().use { connection ->
                    val list = SongLists(connection).of(spoken = false)
                    list.refresh(0)
                    assertEquals(titles, list.songs.map { it.track.title })
                }
            }
            assertEquals(listOf(200, 200, 304, 304), answers)
        }

    @Test
    fun listsFromBeforeAChangeNeverShowAgain() {
        connection().use { connection ->
            connection.shownAlbums()
            Thread.sleep(20)
            connection.libraryChanged()
            up = false
            assertEquals(false to emptyList<List<String>>(), connection.shownAlbums())
        }
        // Also after the app restarts, until the server has answered once.
        connection().use { assertEquals(false to emptyList<List<String>>(), it.shownAlbums()) }
        up = true
        Thread.sleep(20)
        val first = titles.take(2)
        connection().use { assertEquals(true to listOf(first), it.shownAlbums()) }
        // The server still had the same list, so it was not sent again.
        assertEquals(listOf(200, 304), answers)
        up = false
        connection().use { assertEquals(true to listOf(first), it.shownAlbums()) }
    }

    @Test
    fun whatIsGoneFromTheServerStopsShowing() {
        connection().use { it.shownAlbums() }
        gone = true
        connection().use { assertEquals(false to listOf(titles.take(2)), it.shownAlbums()) }
        connection().use { assertEquals(false to emptyList<List<String>>(), it.shownAlbums()) }
    }

    @Test
    fun savedListsDoNotWaitForASlowServer() {
        connection().use { it.shownAlbums() }
        slow = true
        connection().use { connection ->
            repeat(8) {
                val request = Request.Builder().url(PairedOrigin.mediaUrl("/api/v1/slow/$it")).build()
                connection.client.newCall(request).enqueue(Ignore)
            }
            val saved = runBlocking { withTimeoutOrNull(2_000) { connection.savedLibrary?.listLibraryAlbums() } }
            assertEquals(titles.take(2), saved?.items?.map { it.title })
        }
    }

    private object Ignore : Callback {
        override fun onFailure(
            call: Call,
            e: IOException,
        ) = Unit

        override fun onResponse(
            call: Call,
            response: Response,
        ) = response.close()
    }

    @Test
    fun songsFromTheLastVisitCanPlayWithoutTheServer() =
        runBlocking {
            connection().use { SongLists(it).of(spoken = false).refresh(0) }
            up = false
            connection().use { connection ->
                val list = SongLists(connection).of(spoken = false)
                list.refresh(0)
                assertEquals(titles.size, list.songs.size)
                assertTrue(list.complete)
                assertFalse(list.failed)
                val stories = SongLists(connection).of(spoken = true)
                stories.refresh(0)
                assertTrue(stories.failed)
            }
        }
}
