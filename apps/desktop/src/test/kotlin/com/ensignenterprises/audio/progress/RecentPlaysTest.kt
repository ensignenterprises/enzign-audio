package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.infrastructure.ApiClient
import com.ensignenterprises.audio.library.ListeningHistory
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.playback.DesktopRecentPlays
import com.ensignenterprises.audio.playback.PlaybackItem
import com.ensignenterprises.audio.playback.PlaybackTimeline
import com.ensignenterprises.audio.playback.playedEntry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class RecentPlaysTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val server = MockWebServer().apply { start() }
    private val api = ApiClient(baseUrl = server.url("/api/v1/").toString(), callFactory = OkHttpClient())
        .createService(ProgressApi::class.java)
    private val preferences by lazy { DesktopPreferences(folder.root.toPath().resolve("preferences.properties")) }

    @After
    fun stop() = server.shutdown()

    private fun song(id: String, album: String) =
        PlaybackItem(id, "Song $id", "Test Artist", "Album $album", albumId = album)

    private fun listening() = ServerListening(api, ListeningHistory(preferences), preferences)

    private fun answer(vararg recents: String) {
        server.enqueue(MockResponse().setBody("""{"items":[${recents.joinToString()}]}"""))
        server.enqueue(MockResponse().setBody("""{"items":[]}"""))
    }

    private val lastNight = """{"kind":"album","id":"old","playedAt":"2026-01-01T22:00:00Z",
        "album":{"id":"old","title":"Last Night","trackCount":9,"hasCover":false}}"""

    @Test
    fun aPlayCountsAsItsStoryItsAlbumOrTheSong() {
        val album = PlaybackTimeline(listOf(song("1", "a"), song("2", "a")))
        assertEquals("album/a", album.playedEntry(1)?.key)
        // From Songs, a playlist, a folder or favorites the queue mixes albums.
        val mixed = PlaybackTimeline(listOf(song("1", "a"), song("2", "b")))
        assertEquals("track/2", mixed.playedEntry(1)?.key)
        assertEquals("album/b", mixed.playedEntry(1)?.album?.key)
        assertEquals("track/1", PlaybackTimeline(listOf(song("1", "a"))).playedEntry(0)?.key)
        val part = PlaybackItem("p", "Part 1", "Test Author", "Test Story", bookId = "s")
        assertEquals("book/s", PlaybackTimeline(listOf(part)).playedEntry(0)?.key)
        assertNull(mixed.playedEntry(5))
    }

    @Test
    fun songsPlayedTodayShowAboveLastNightAtOnce() = runBlocking {
        preferences.update("recents-moved" to true)
        val listening = listening()
        answer(lastNight)
        listening.refresh()
        assertEquals(listOf("album/old"), listening.recent.map(ShelfEntry::key))

        val following = launch(start = CoroutineStart.UNDISPATCHED) { listening.follow() }
        val player = DesktopRecentPlays(preferences)
        val songs = PlaybackTimeline(listOf(song("1", "a"), song("2", "b")))
        player.heard(songs, 0)
        // Adding a song to the queue doesn't start this one again.
        player.heard(PlaybackTimeline(songs.items + song("3", "a")), 0)
        player.interrupted()
        player.heard(songs, 1)
        withTimeout(5_000) { while (listening.recent.size < 3) delay(10) }
        assertEquals(listOf("track/2", "track/1", "album/old"), listening.recent.map(ShelfEntry::key))
        following.cancel()

        // The same after a restart, before the server answers.
        assertEquals(listOf("track/2", "track/1", "album/old"), listening().recent.map(ShelfEntry::key))
    }

    @Test
    fun playsAtTheSameMomentKeepTheirOrder() = runBlocking {
        val log = PlayLog(preferences) { 1_000L }
        log.record(ShelfEntry("1", "One", null, book = false, song = true))
        log.record(ShelfEntry("2", "Two", null, book = false, song = true))
        assertEquals(listOf("track/2", "track/1"), listening().recent.map(ShelfEntry::key))
        repeat(2) { server.enqueue(MockResponse().setResponseCode(204)) }
        log.flush(api)
        assertEquals("/api/v1/me/recents/track/1", server.takeRequest(1, TimeUnit.SECONDS)?.path)
    }

    @Test
    fun playsWithoutAConnectionArriveLaterInOrder() = runBlocking {
        preferences.update("recents-moved" to true)
        var clock = 1_000_000L
        val log = PlayLog(preferences) { clock }
        log.record(ShelfEntry("1", "One", null, book = false, song = true))
        clock += 1_000
        log.record(ShelfEntry("s", "Story", null, book = true))
        server.enqueue(MockResponse().setResponseCode(503))
        log.flush(api)
        assertEquals("/api/v1/me/recents/track/1", server.takeRequest(1, TimeUnit.SECONDS)?.path)

        clock += 3_600_000
        // Gone from the library: it must not hold up the next one.
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(204))
        log.flush(api)
        assertEquals("/api/v1/me/recents/track/1", server.takeRequest(1, TimeUnit.SECONDS)?.path)
        val story = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/api/v1/me/recents/book/s", story.path)
        assertEquals("""{"playedAt":"1970-01-01T00:16:41Z"}""", story.body.readUtf8())
        log.flush(api)
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun songsFromTheServerShowAndOpenTheirAlbum() = runBlocking {
        preferences.update("recents-moved" to true)
        val track = """{"id":"7","mediaUrl":"/api/v1/media/tracks/7","title":"Carried Over","artist":"Test Artist",
            "durationMs":1000,"codec":"mp3","hasCover":false,"chapters":[],"albumId":"a","collection":"Test Album"}"""
        answer("""{"kind":"track","id":"7","playedAt":"2026-01-01T22:00:00Z","track":$track}""", lastNight)
        val listening = listening()
        listening.refresh()
        assertEquals(listOf("track/7", "album/old"), listening.recent.map(ShelfEntry::key))
        val restored = ListeningHistory(preferences).recent.first()
        assertNotNull(restored.album)
        assertEquals("album/a", restored.album?.key)
        assertEquals("Test Album", restored.album?.title)
    }
}
