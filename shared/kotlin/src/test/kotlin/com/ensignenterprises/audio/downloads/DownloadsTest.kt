package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.connection.PairedOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

class DownloadsTest {
    @get:Rule val files = TemporaryFolder()

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val album = CopyOnWriteArrayList(listOf("one", "two"))
    private val audio = ConcurrentHashMap<String, ByteArray>()
    private val ranges = CopyOnWriteArrayList<String?>()

    @Volatile private var breakOnce = false

    @Volatile private var online = true

    @Volatile private var metered = false

    /** A track the server answers 500 for, and one whose answer always breaks off. */
    @Volatile private var failing: String? = null

    @Volatile private var breaking: String? = null

    @Volatile private var unknownLength = false

    @Volatile private var slow = false

    @Volatile private var albumMoved = false

    @Volatile private var wrongRange = false

    @Before
    fun start() {
        listOf("one", "two", "three").forEach { id -> audio[id] = ByteArray(SIZE) { (it * id.length).toByte() } }
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = respond(request)
            }
        server.start()
    }

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun aDownloadedAlbumOpensAndPlaysWithoutTheServer() =
        runBlocking {
            val folder = folder()
            val downloads = downloads(folder)
            assertTrue(downloads.add(SavedKind.ALBUM, "a"))
            val done = downloads.until { it.library.progress("album/a")?.finished == true }
            assertEquals("Downloaded", done.library.progress("album/a")?.label())
            assertEquals(2L * SIZE, done.library.bytes)
            online = false

            // A new start of the app, still offline.
            val client = client(folder())
            client.get("/api/v1/media/tracks/one").use {
                assertEquals(200, it.code)
                assertArrayEquals(audio["one"], it.body?.bytes())
            }
            val detail = library(client).getLibraryAlbum("a")
            assertEquals(listOf("one", "two"), detail.tracks.map { it.id })
            library(client).getLibraryCover("album", "a").use { assertEquals("picture", it.string()) }
        }

    @Test
    fun aBrokenDownloadGoesOnWhereItStopped() =
        runBlocking {
            breakOnce = true
            val downloads = downloads(folder())
            assertTrue(downloads.add(SavedKind.ALBUM, "a"))
            downloads.until { it.library.progress("album/a")?.finished == true }
            assertNull(ranges.first())
            assertTrue(ranges.toString(), ranges[1]?.startsWith("bytes=") == true && ranges[1] != "bytes=0-")
            client(folder()).get("/api/v1/media/tracks/one").use { assertArrayEquals(audio["one"], it.body?.bytes()) }
        }

    @Test
    fun anUnfinishedDownloadGoesOnAfterARestart() =
        runBlocking {
            val before = folder()
            val waiting = SavedTrack("one", "Song", "/api/v1/media/tracks/one")
            before.save(SavedLibrary(listOf(SavedCollection(SavedKind.ALBUM, "a", "Album", null, listOf("one"))), mapOf("one" to waiting)))
            before.unfinished("one").apply { parentFile?.mkdirs() }.writeBytes(checkNotNull(audio["one"]).copyOf(SIZE / 2))
            before.version("one").writeText("\"one\"")
            val downloads = downloads(folder())
            downloads.start()
            downloads.until { it.library.tracks["one"]?.state == SavedState.DONE }
            assertEquals("bytes=${SIZE / 2}-", ranges.first())
            assertArrayEquals(audio["one"], folder().audio("one").readBytes())
        }

    @Test
    fun removingKeepsOnlyWhatAnotherDownloadNeeds() =
        runBlocking {
            val folder = folder()
            val downloads = downloads(folder)
            downloads.add(SavedKind.ALBUM, "a")
            downloads.add(SavedKind.PLAYLIST, "p")
            downloads.until { state -> state.library.tracks.size == 3 && state.library.nextWaiting(emptySet()) == null }
            downloads.remove("album/a")
            val left = downloads.until { it.library.collection("album/a") == null }.library
            assertEquals(setOf("two", "three"), left.tracks.keys)
            assertFalse(folder.audio("one").exists())
            assertTrue(folder.audio("two").exists())
        }

    @Test
    fun aChangedAlbumIsBroughtUpToDateOnTheNextStart() =
        runBlocking {
            val first = downloads(folder())
            first.add(SavedKind.ALBUM, "a")
            first.until { it.library.progress("album/a")?.finished == true }
            album.add("three")
            album.remove("one")
            val next = folder()
            val downloads = downloads(next)
            downloads.start()
            downloads.until { it.library.tracks.keys == setOf("two", "three") && it.library.progress("album/a")?.finished == true }
            assertFalse(next.audio("one").exists())
            assertTrue(next.audio("three").exists())
        }

    @Test
    fun waitsForWifiUnlessMobileDataIsAllowed() =
        runBlocking {
            metered = true
            val downloads = downloads(folder(), DownloadRules(metered = { metered }))
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.hold == Hold.MOBILE_DATA }
            assertEquals(0, ranges.size)
            downloads.useMobileData(true)
            downloads.until { it.library.progress("album/a")?.finished == true }
            Unit
        }

    @Test
    fun aTrackTheServerLostDoesNotBlockTheRest() =
        runBlocking {
            audio.remove("one")
            val downloads = downloads(folder())
            downloads.add(SavedKind.ALBUM, "a")
            val state = downloads.until { it.library.progress("album/a")?.finished == true }
            assertEquals("1 of 2 downloaded; the server no longer has the rest", state.library.progress("album/a")?.label())
        }

    @Test
    fun aTrackTheServerCannotSendIsSetAsideAndTriedLater() =
        runBlocking {
            failing = "one"
            val downloads = downloads(folder())
            downloads.add(SavedKind.ALBUM, "a")
            val stuck = downloads.until { it.hold == Hold.SERVER_TROUBLE }
            assertEquals(1, stuck.library.progress("album/a")?.done)
            failing = null
            downloads.networkChanged()
            downloads.until { it.library.progress("album/a")?.finished == true }
            Unit
        }

    @Test
    fun aTrackThatKeepsBreakingDoesNotBlockTheRest() =
        runBlocking {
            breaking = "one"
            val downloads = downloads(folder())
            downloads.add(SavedKind.ALBUM, "a")
            val stuck = downloads.until { it.hold == Hold.SERVER_TROUBLE }
            assertEquals(SavedState.DONE, stuck.library.tracks["two"]?.state)
        }

    @Test
    fun aMissingTrackIsTriedAgainWhenTheServerListsIt() =
        runBlocking {
            val bytes = checkNotNull(audio.remove("one"))
            val first = downloads(folder())
            first.add(SavedKind.ALBUM, "a")
            first.until { it.library.tracks["one"]?.state == SavedState.MISSING && it.current == null }
            audio["one"] = bytes
            val next = downloads(folder())
            next.start()
            next.until { it.library.progress("album/a")?.done == 2 }
            Unit
        }

    @Test
    fun aConversionStopsBeforeTheDeviceIsFull() =
        runBlocking {
            unknownLength = true
            audio["one"] = ByteArray(20 * 1024 * 1024)
            val space = AtomicLong(SPARE + 10)
            // Something else, or this file, uses up the room meanwhile.
            val folder = DownloadFolder(File(files.root, "pairing")) { space.getAndSet(SPARE - 1) }
            val downloads = downloads(folder)
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.hold == Hold.NO_SPACE }
            assertFalse(folder.unfinished("one").exists())
        }

    @Test
    fun turningMobileDataOffStopsTheTrackThatIsArriving() =
        runBlocking {
            metered = true
            slow = true
            val downloads = downloads(folder(), DownloadRules(metered = { metered }))
            downloads.useMobileData(true)
            downloads.until { it.library.mobileData }
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.current == "one" && it.received > 0 }
            downloads.useMobileData(false)
            val held = downloads.until { it.hold == Hold.MOBILE_DATA }
            assertEquals(0, held.library.progress("album/a")?.done)
        }

    @Test
    fun aDownloadedAlbumStillOpensAfterTheServerMovedIt() =
        runBlocking {
            val folder = folder()
            val downloads = downloads(folder)
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.library.progress("album/a")?.finished == true }
            albumMoved = true
            assertEquals(2, library(client(folder)).getLibraryAlbum("a").tracks.size)
            downloads.start()
            downloads.remove("album/a")
            downloads.until { it.library.collections.isEmpty() }
            assertFalse(folder.answer(coverPath("album/a")).exists())
            assertFalse(folder.answer(checkNotNull(detailPath("album/a"))).exists())
        }

    @Test
    fun aRangeThatStartsElsewhereIsNotAppended() =
        runBlocking {
            breakOnce = true
            wrongRange = true
            val downloads = downloads(folder())
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.library.progress("album/a")?.finished == true }
            assertArrayEquals(audio["one"], folder().audio("one").readBytes())
        }

    @Test
    fun anIndexThatCannotBeReadIsLeftAlone() =
        runBlocking {
            val root = File(files.root, "pairing")
            // Reading a folder fails the way a failing disk does.
            File(root, "index.json/x").mkdirs()
            val kept = File(root, "audio/kept").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
            val downloads = downloads(folder())
            downloads.start()
            assertFalse(downloads.add(SavedKind.ALBUM, "a"))
            assertTrue(kept.exists())
        }

    @Test
    fun withoutAServerItKeepsWaitingForTheConnection() =
        runBlocking {
            val downloads = downloads(folder())
            slow = true
            downloads.add(SavedKind.ALBUM, "a")
            online = false
            slow = false
            downloads.until { it.hold == Hold.NO_CONNECTION }
            // Long enough for several tries at each track.
            val later = withTimeoutOrNull(500) { downloads.state.first { it.hold == Hold.SERVER_TROUBLE } }
            assertNull(later)
            online = true
            downloads.networkChanged()
            downloads.until { it.library.progress("album/a")?.finished == true }
            Unit
        }

    @Test
    fun aTrackThatDoesNotFitIsFetchedOnceAndLetsOthersGoFirst() =
        runBlocking {
            unknownLength = true
            audio["one"] = ByteArray(40 * 1024 * 1024)
            // Room for about 20 MB and the small track.
            val folder = DownloadFolder(File(files.root, "pairing")) { root ->
                SPARE + 20L * 1024 * 1024 - root.walk().filter { it.isFile }.sumOf { it.length() }
            }
            val downloads = downloads(folder)
            downloads.add(SavedKind.ALBUM, "a")
            val full = downloads.until { it.hold == Hold.NO_SPACE }
            assertEquals(SavedState.DONE, full.library.tracks["two"]?.state)
            val asked = ranges.size
            downloads.networkChanged()
            downloads.until { it.hold == null }
            downloads.until { it.hold == Hold.NO_SPACE }
            assertEquals(asked, ranges.size)
        }

    @Test
    fun answersNoDownloadNeedsAreSwept() =
        runBlocking {
            val folder = folder()
            folder.saveAnswer(coverPath("album/old"), byteArrayOf(1))
            folder.saveAnswer(checkNotNull(detailPath("album/old")), byteArrayOf(1))
            val downloads = downloads(folder)
            downloads.add(SavedKind.ALBUM, "a")
            downloads.until { it.library.progress("album/a")?.finished == true }
            downloads.start()
            withTimeout(5_000) { while (folder.answer(coverPath("album/old")).exists()) delay(5) }
            assertTrue(folder.answer(checkNotNull(detailPath("album/a"))).exists())
            assertTrue(folder.answer(coverPath("album/a")).exists())
        }

    @Test
    fun leavingThePageDoesNotCancelTheDownload() =
        runBlocking {
            val downloads = downloads(folder())
            val page = launch(start = CoroutineStart.UNDISPATCHED) { downloads.add(SavedKind.ALBUM, "a") }
            page.cancelAndJoin()
            downloads.until { it.library.progress("album/a")?.finished == true }
            Unit
        }

    @Test
    fun downloadsGoOnOnceTheServerIsBack() =
        runBlocking {
            val downloads = downloads(folder())
            downloads.add(SavedKind.ALBUM, "a")
            online = false
            downloads.until { it.hold == Hold.NO_CONNECTION || it.library.progress("album/a")?.finished == true }
            online = true
            downloads.until { it.library.progress("album/a")?.finished == true }
            assertFalse(downloads.add(SavedKind.ALBUM, "unknown"))
        }

    private fun folder() = DownloadFolder(File(files.root, "pairing"))

    private fun client(folder: DownloadFolder): OkHttpClient =
        OkHttpClient
            .Builder()
            .retryOnConnectionFailure(false)
            .addInterceptor(DownloadedAnswers(folder))
            .addInterceptor { chain ->
                val url = chain.request().url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
                chain.proceed(chain.request().newBuilder().url(url).build())
            }.build()

    private fun library(client: OkHttpClient) = PairedOrigin.api(client).createService(LibraryApi::class.java)

    private fun downloads(
        folder: DownloadFolder,
        rules: DownloadRules = DownloadRules(),
    ): Downloads {
        val client = client(folder)
        val playlists = PairedOrigin.api(client).createService(PlaylistsApi::class.java)
        val source = DownloadSource(library(client), playlists, client) { online }
        return Downloads(folder, source, scope, rules, patience = 10.milliseconds)
    }

    private suspend fun Downloads.until(ready: (DownloadsState) -> Boolean) = withTimeout(10_000) { state.first(ready) }

    private fun OkHttpClient.get(path: String) = newCall(Request.Builder().url(PairedOrigin.mediaUrl(path)).build()).execute()

    private fun respond(request: RecordedRequest): MockResponse {
        if (!online) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        val path = request.path.orEmpty()
        return when {
            path == "/api/v1/library/albums/a" && !albumMoved -> {
                val entry = """{"id":"a","title":"Album","artist":"Someone","trackCount":${album.size},"hasCover":true}"""
                json("""{"album":$entry,"tracks":[${album.joinToString { track(it) }}]}""")
            }
            path == "/api/v1/me/playlists/p" -> {
                val items = listOf("two", "three").mapIndexed { i, id -> """{"id":"i$i","trackId":"$id","addedAt":"$TIME","track":${track(id)}}""" }
                val list = """{"id":"p","name":"List","itemCount":2,"createdAt":"$TIME","updatedAt":"$TIME"}"""
                json("""{"playlist":$list,"items":[${items.joinToString()}]}""")
            }
            "/covers/" in path -> MockResponse().setHeader("Content-Type", "image/jpeg").setBody("picture")
            "/media/tracks/" in path -> media(request, path.substringAfterLast('/'))
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun media(
        request: RecordedRequest,
        id: String,
    ): MockResponse {
        val bytes = audio[id] ?: return MockResponse().setResponseCode(404)
        if (id == failing) return MockResponse().setResponseCode(500)
        val range = request.getHeader("Range")
        ranges += range
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val response =
            MockResponse()
                .setHeader("Content-Type", "audio/flac")
                .setHeader("ETag", "\"$id\"")
                .setBody(Buffer().write(bytes, from, bytes.size - from))
        if (range != null) {
            val start = if (wrongRange) from + 1 else from
            response.setResponseCode(206).setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
        }
        if (unknownLength || id == breaking) response.removeHeader("ETag").setChunkedBody(Buffer().write(bytes), CHUNK)
        if (slow) response.throttleBody(SIZE / 100L, 50, TimeUnit.MILLISECONDS)
        if (breakOnce || id == breaking) {
            breakOnce = false
            response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }
        return response
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun track(id: String) =
        """{"id":"$id","title":"Song $id","durationMs":1000,"codec":"flac","hasCover":false,"chapters":[],""" +
            """"mediaUrl":"/api/v1/media/tracks/$id"}"""

    private companion object {
        const val SIZE = 200_000
        const val CHUNK = 64 * 1024
        const val SPARE = 200L * 1024 * 1024
        const val TIME = "2026-12-24T00:00:00Z"
    }
}
