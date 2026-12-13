package com.ensignenterprises.audio.controls

import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.playback.NowPlaying
import com.ensignenterprises.audio.playback.PlaybackProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsKeysTest {
    @Test
    fun releaseKeysOnPauseStopFailureOrEnd() {
        val track = LibraryTrack("1", "/silence", "Silence", 5000, "wav", false, emptyList())
        val playing = NowPlaying(listOf(track))
        assertTrue(playing.claimWindowsKeys)
        assertFalse(playing.copy(paused = true).claimWindowsKeys)
        assertFalse(playing.copy(failed = true).claimWindowsKeys)
        assertFalse(playing.copy(progress = PlaybackProgress(ended = true)).claimWindowsKeys)
        assertFalse(NowPlaying().claimWindowsKeys)
    }
}
