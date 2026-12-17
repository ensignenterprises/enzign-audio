package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.savePosition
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
    fun convertsLinearGainToMpvsCubicVolume() {
        assertEquals(100.0, mpvVolume(1f), 1e-9)
        // -6 dB is about half the amplitude; mpv needs 79.4 to play it at half, not 50.
        assertEquals(79.37, mpvVolume(0.5f), 0.01)
    }
}
