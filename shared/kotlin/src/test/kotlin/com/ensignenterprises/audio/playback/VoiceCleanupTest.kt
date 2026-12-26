@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.CleanVoice
import com.ensignenterprises.audio.api.models.CleanVoiceRequest
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

class VoiceCleanupTest {
    private val player = StoryPlayer()
    private val voices = CleanVoices(Settings())
    private val server = CleaningServer()

    @Test
    fun aPlayingStoryPausesAndGoesOnCleanedAFewSecondsEarlier() = test { cleanup ->
        cleanup.turnOn()
        assertTrue("The story kept playing", player.now.showPlay)
        assertEquals("book", cleanup.preparing)
        server.answer(ready = false)
        assertFalse(cleanup.isOn("book"))
        server.answer(ready = true)
        until { cleanup.preparing == null }

        assertEquals(listOf(57_000L, 57_000L), server.positions)
        assertEquals(listOf(57_000L), player.reloads)
        assertFalse("The story stayed paused", player.now.showPlay)
        assertTrue(cleanup.isOn("book"))
    }

    @Test
    fun keepListeningPlaysTheOriginalAndSwitchesWhereTheListenerIs() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        cleanup.keepListening()
        player.moveTo(68_000)
        // Ten seconds went by, so the answer is about the wrong place.
        server.answer(ready = true)
        until { server.positions.size == 2 }
        assertEquals(emptyList<Long>(), player.reloads)
        player.moveTo(68_500)
        server.answer(ready = true)
        until { cleanup.preparing == null }

        assertEquals(listOf(57_000L, 68_000L), server.positions)
        assertEquals(listOf(68_500L), player.reloads)
        assertFalse(player.now.showPlay)
    }

    @Test
    fun pausingAgainAfterKeepListeningIsUpToTheListener() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        cleanup.keepListening()
        player.moveTo(60_500)
        player.togglePlayback()
        server.answer(ready = true)
        until { cleanup.preparing == null }
        assertEquals(listOf(60_500L), player.reloads)
        assertTrue("The story started by itself", player.now.showPlay)
    }

    @Test
    fun playPressedElsewhereCountsAsKeepListening() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        player.togglePlayback()
        repeat(5) { yield() }
        player.togglePlayback()
        cleanup.turnOff()
        assertTrue("The story started by itself", player.now.showPlay)
    }

    @Test
    fun leavingTheScreenDoesNotLeaveTheStoryPaused() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        cleanup.stopWaiting()
        assertFalse(player.now.showPlay)
        assertNull(cleanup.preparing)
        cleanup.stopWaiting()
        assertFalse(player.now.showPlay)
    }

    @Test
    fun turningOffAppliesToTheStoryBeingPlayed() = test { cleanup ->
        voices.set("other", true)
        cleanup.turnOn()
        until { server.waiting }
        player.open("other", 1000)
        cleanup.turnOff()
        assertFalse(cleanup.isOn("other"))
        assertEquals(listOf(1000L), player.reloads)
        assertFalse(player.now.showPlay)
    }

    @Test
    fun aRefusalEndsTheWaitAtOnce() = test { cleanup ->
        cleanup.turnOn()
        server.answer(ready = false)
        server.refuse()
        until { cleanup.preparing == null }
        assertEquals("book", cleanup.failed)
        assertFalse("The story stayed paused", player.now.showPlay)
    }

    @Test
    fun aPausedStoryStaysPausedInPlace() = test { cleanup ->
        player.togglePlayback()
        cleanup.turnOn()
        server.answer(ready = true)
        until { cleanup.preparing == null }
        assertEquals(listOf(60_000L), player.reloads)
        assertTrue(player.now.showPlay)
    }

    @Test
    fun cancellingGoesOnWithTheOriginal() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        cleanup.turnOff()
        assertNull(cleanup.preparing)
        assertFalse(player.now.showPlay)
        assertFalse(cleanup.isOn("book"))
        assertEquals(emptyList<Long>(), player.reloads)
    }

    @Test
    fun turningItOffReturnsToTheOriginalInPlace() = test { cleanup ->
        voices.set("book", true)
        assertTrue(cleanup.canToggle("book"))
        assertFalse(cleanup.canToggle("other"))
        cleanup.turnOff()
        assertFalse(cleanup.isOn("book"))
        assertFalse(cleanup.canToggle("book"))
        cleanup.capable = true
        assertTrue(cleanup.canToggle("book"))
        assertEquals(listOf(60_000L), player.reloads)
        assertFalse(player.now.showPlay)
    }

    @Test
    fun aServerThatKeepsFailingLeavesTheOriginalPlaying() = test { cleanup ->
        cleanup.turnOn()
        repeat(3) { server.fail() }
        until { cleanup.preparing == null }
        assertEquals("book", cleanup.failed)
        assertFalse(cleanup.isOn("book"))
        assertFalse("The story stayed paused", player.now.showPlay)
    }

    @Test
    fun anotherStoryIsNotTouched() = test { cleanup ->
        cleanup.turnOn()
        until { server.waiting }
        player.open("other", 1000)
        server.answer(ready = true)
        until { cleanup.preparing == null }
        assertFalse(cleanup.isOn("book") || cleanup.isOn("other"))
        assertEquals(emptyList<Long>(), player.reloads)
        assertNull(cleanup.failed)
    }

    @Test
    fun onlyChosenStoriesAskForACleanedFile() {
        val plain = "https://server/api/v1/media/tracks/part?formats=mp4:aac".toHttpUrl()
        voices.set("book", true)
        val clean = voices.url(plain, "book")
        assertEquals("clean", clean.queryParameter("voice"))
        assertEquals("mp4:aac", clean.queryParameter("formats"))
        assertEquals("Applied twice", clean, voices.url(clean, "book"))
        assertEquals(plain, voices.url(plain, "other"))
        assertEquals(plain, voices.url(plain, null))
        voices.set("book", false)
        assertEquals(plain, voices.url(clean, "book"))
    }

    private fun test(block: suspend CoroutineScope.(VoiceCleanup) -> Unit) = runBlocking {
        withTimeout(20_000) {
            block(VoiceCleanup(player, server.api, voices, this))
            coroutineContext.cancelChildren()
        }
    }
}

private suspend fun until(condition: () -> Boolean) {
    while (!condition()) yield()
}

/** Holds each request until the test answers it. */
private class CleaningServer {
    val positions = mutableListOf<Long>()
    private var pending: CompletableDeferred<CleanVoice>? = null
    val waiting get() = pending != null

    @Suppress("UNCHECKED_CAST")
    val api =
        Proxy.newProxyInstance(LibraryApi::class.java.classLoader, arrayOf(LibraryApi::class.java)) { _, method, args ->
            check(method.name == "prepareCleanVoice" && args[0] == "part")
            positions += (args[1] as CleanVoiceRequest).positionMs
            val request = CompletableDeferred<CleanVoice>().also { pending = it }
            // A cancelled app request ends, as Retrofit's do.
            val answer: suspend () -> CleanVoice = { request.await() }
            answer.startCoroutineUninterceptedOrReturn(args[2] as Continuation<CleanVoice>)
        } as LibraryApi

    suspend fun answer(ready: Boolean) {
        next().complete(CleanVoice(ready))
    }

    suspend fun refuse() {
        val body = "{}".toResponseBody()
        next().completeExceptionally(HttpException(Response.error<CleanVoice>(503, body)))
    }

    suspend fun fail() {
        next().completeExceptionally(IOException("offline"))
    }

    private suspend fun next(): CompletableDeferred<CleanVoice> {
        until { waiting }
        return checkNotNull(pending).also { pending = null }
    }
}

private class StoryPlayer : PlaybackEngine {
    override val progress = MutableStateFlow(PlaybackProgress())
    val reloads = mutableListOf<Long>()
    val now get() = progress.value

    init {
        open("book", 60_000)
    }

    fun open(
        book: String,
        positionMs: Long,
    ) {
        val part = PlaybackItem("part", "Part", bookId = book)
        progress.value = PlaybackProgress(PlaybackTimeline(listOf(part)), positionMs = positionMs, showPlay = false)
    }

    fun moveTo(positionMs: Long) {
        progress.value = now.copy(positionMs = positionMs)
    }

    override fun togglePlayback() {
        progress.value = now.copy(showPlay = !now.showPlay)
    }

    override fun reload(positionMs: Long) {
        reloads += positionMs
        moveTo(positionMs)
    }

    override fun seekTo(positionMs: Long) = error("unexpected")

    override fun seekTo(
        index: Int,
        positionMs: Long,
    ) = error("unexpected")

    override fun seekToNextMediaItem() = error("unexpected")

    override fun seekToPreviousMediaItem() = error("unexpected")

    override fun setPlaybackSpeed(speed: Float) = error("unexpected")

    override fun setShuffle(enabled: Boolean) = error("unexpected")

    override fun setRepeat(repeat: RepeatMode) = error("unexpected")

    override fun loadQueue(queue: QueueStart) = error("unexpected")

    override fun insertMusic(
        entry: QueueEntry,
        next: Boolean,
    ) = error("unexpected")

    override fun moveMediaItem(
        from: Int,
        to: Int,
    ) = error("unexpected")

    override fun removeMediaItem(index: Int) = error("unexpected")
}

private class Settings : ShelfPreferences {
    private val values = mutableMapOf<String, Any>()
    override val keys: Set<String> get() = values.keys
    override val changes: Flow<Unit> = MutableStateFlow(Unit)

    override fun getString(
        key: String,
        default: String?,
    ): String? = values[key] as? String ?: default

    override fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = values[key] as? Boolean ?: default

    override fun getLong(
        key: String,
        default: Long,
    ): Long = values[key] as? Long ?: default

    override fun getFloat(
        key: String,
        default: Float,
    ): Float = values[key] as? Float ?: default

    override fun update(vararg values: Pair<String, Any?>) {
        values.forEach { (key, value) -> if (value == null) this.values.remove(key) else this.values[key] = value }
    }
}
