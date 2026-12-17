package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.library.ListeningHistory
import com.ensignenterprises.audio.library.nextStoryIndex
import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.savePosition
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookProgressTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun recognisesAnUnchangedPositionSoItsTimestampIsKept() {
        val preferences = DesktopPreferences(folder.root.toPath().resolve("preferences.properties"))
        val saved = BookPosition("book", "part-2", positionMs = 600_000, updatedAtMs = 1_000, rate = 1.25f, finished = false)
        preferences.savePosition(saved)

        assertTrue(preferences.holdsPosition(saved.copy(updatedAtMs = 9_000)))
        assertFalse(preferences.holdsPosition(saved.copy(positionMs = 600_500)))
        assertFalse(preferences.holdsPosition(saved.copy(partId = "part-3")))
    }

    @Test
    fun periodicSaveChangesContinueWithoutAPlaybackTransition() = runBlocking {
        val preferences = DesktopPreferences(folder.root.toPath().resolve("preferences.properties"))
        val history = ListeningHistory(preferences)
        val ids = listOf("part-1", "part-2", "part-3")
        val latest = history.observePositions(ids)
        preferences.savePosition(BookPosition("part-1", "file-1", 60_000, 1_000))
        val initial = latest.first()
        assertEquals(0, nextStoryIndex(ids.map { initial[it] }))

        val part3 = BookPosition("part-3", "file-3", 5_000, 2_000)
        val updated = withTimeout(5_000) {
            // Save after the screen's initial read, as the playback worker does during playback.
            latest.first { positions ->
                if ("part-3" !in positions) preferences.savePosition(part3)
                "part-3" in positions
            }
        }
        assertEquals(part3, updated["part-3"])
        assertEquals(2, nextStoryIndex(ids.map { updated[it] }))
    }

    @Test
    fun convertsLinearGainToMpvsCubicVolume() {
        assertEquals(100.0, mpvVolume(1f), 1e-9)
        // -6 dB is about half the amplitude; mpv needs 79.4 to play it at half, not 50.
        assertEquals(79.37, mpvVolume(0.5f), 0.01)
    }
}
