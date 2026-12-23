package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class MoveToStoriesTest {
    private val player = SongPlayer()

    @Test
    fun aMovedSongGoesOnAsAStoryInTheSamePlace() = runBlocking {
        player.engine.continueAsStory("tape", "story", library)
        val queue = checkNotNull(player.loaded)
        assertEquals(listOf("tape"), queue.entries.map { it.item.id })
        assertEquals("story", queue.entries.single().item.bookId)
        assertEquals(POSITION, queue.positionMs)
        assertEquals("It stayed in the music queue", listOf(1), player.removed)
        assertFalse("It stopped playing", player.now.showPlay)
    }

    @Test
    fun aPausedSongStaysPaused() = runBlocking {
        player.progress.value = player.now.copy(showPlay = true)
        player.engine.continueAsStory("tape", "story", library)
        assertEquals("story", player.now.item?.bookId)
        assertTrue("It started by itself", player.now.showPlay)
    }

    @Test
    fun anotherSongIsNotInterrupted() = runBlocking {
        player.progress.value = player.now.copy(itemIndex = 0)
        player.engine.continueAsStory("tape", "story", library)
        assertNull(player.loaded)
        assertEquals(emptyList<Int>(), player.removed)
    }

    private val library =
        Proxy.newProxyInstance(LibraryApi::class.java.classLoader, arrayOf(LibraryApi::class.java)) { _, method, args ->
            check(method.name == "getLibraryBook" && args[0] == "story")
            val part = LibraryTrack("tape", "/media/tape", "Tape", POSITION * 2, "mp3", false, emptyList(), bookId = "story")
            LibraryBookDetail(LibraryBook("story", "Tape", 1, POSITION * 2, false), listOf(part))
        } as LibraryApi
}

private const val POSITION = 60_000L

/** Plays the second of two songs. */
private class SongPlayer {
    private val songs = listOf("song", "tape").map { PlaybackItem(it, it) }
    val progress =
        MutableStateFlow(
            PlaybackProgress(
                PlaybackTimeline(songs),
                itemIndex = 1,
                positionMs = POSITION,
                showPlay = false,
                commands = setOf(PlaybackCommand.EDIT_QUEUE),
            ),
        )
    val now get() = progress.value
    var loaded: QueueStart? = null
    val removed = mutableListOf<Int>()

    val engine =
        Proxy.newProxyInstance(
            PlaybackEngine::class.java.classLoader,
            arrayOf(PlaybackEngine::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getProgress" -> progress
                "currentProgress" -> now
                "removeMediaItem" -> removed += args[0] as Int
                "togglePlayback" -> progress.value = now.copy(showPlay = !now.showPlay)
                "loadQueue" -> {
                    val queue = (args[0] as QueueStart).also { loaded = it }
                    val items = PlaybackTimeline(queue.entries.map { it.item })
                    progress.value = now.copy(timeline = items, itemIndex = queue.index, showPlay = false)
                }
                else -> error("unexpected ${method.name}")
            }
        } as PlaybackEngine
}
