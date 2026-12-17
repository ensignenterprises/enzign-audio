package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class QueueNavigationTest {
    private val entries = listOf("first", "second", "third").map { id ->
        val track = LibraryTrack(id, "/silence.wav", id, 5000, "wav", false, emptyList())
        QueueEntry(track, PlaybackItem(id, id), PairedOrigin.mediaUrl(track.mediaUrl))
    }

    @Test
    fun shuffleFollowsPlayOrderAndRepeatAllWrapsTheQueue() {
        val state = NowPlaying(entries, index = 0, shuffle = true, order = listOf(2, 0, 1))
        assertEquals(1, state.nextIndex(1))
        assertEquals(2, state.nextIndex(-1))
        assertNull(state.copy(index = 1).nextIndex(1, automatic = true))
        assertEquals(2, state.copy(index = 1, repeat = RepeatMode.ALL).nextIndex(1, automatic = true))
    }

    @Test
    fun repeatOneRepeatsAtEndButManualSkipMovesToNextTrack() {
        val state = NowPlaying(entries, repeat = RepeatMode.ONE)
        assertEquals(0, state.nextIndex(1, automatic = true))
        assertEquals(1, state.nextIndex(1))
    }

    @Test
    fun naturalEndFinishesTheBookWhenTheFolderQueueContinues() {
        val stories = entries.mapIndexed { i, entry ->
            entry.copy(item = entry.item.copy(bookId = if (i < 2) "one" else "two", music = false))
        }
        val state = NowPlaying(stories)
        assertFalse(state.endsBook())
        assertTrue(state.copy(index = 1).endsBook())
        assertTrue(state.copy(index = 2).endsBook())
        assertFalse(state.copy(index = 1, repeat = RepeatMode.ONE).endsBook())
    }
}
