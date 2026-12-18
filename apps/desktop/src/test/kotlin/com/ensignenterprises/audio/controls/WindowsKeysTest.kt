package com.ensignenterprises.audio.controls

import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.playback.MpvProgress
import com.ensignenterprises.audio.playback.NowPlaying
import com.ensignenterprises.audio.playback.PlaybackItem
import com.ensignenterprises.audio.playback.QueueEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsKeysTest {
    @Test
    fun releaseKeysOnLibraryPauseStopFailureOrEnd() {
        val track = LibraryTrack("1", "/silence", "Silence", 5000, "wav", false, emptyList())
        val playing = NowPlaying(listOf(QueueEntry(track, PlaybackItem(track.id, track.title), PairedOrigin.mediaUrl(track.mediaUrl))))
        assertTrue(DesktopMediaState(library = playing).claimWindowsKeys)
        assertFalse(DesktopMediaState(library = playing.copy(paused = true)).claimWindowsKeys)
        assertFalse(DesktopMediaState(library = playing.copy(failed = true)).claimWindowsKeys)
        assertFalse(DesktopMediaState(library = playing.copy(progress = MpvProgress(ended = true))).claimWindowsKeys)
        assertFalse(DesktopMediaState().claimWindowsKeys)
    }

    @Test
    fun keepKeysDuringNarrationAndWhileItsSessionIsPaused() {
        val reading = ReadingMedia("example", "Story", "Chapter", playing = true, speed = 1f)
        assertTrue(DesktopMediaState(reading = reading).claimWindowsKeys)
        assertTrue(DesktopMediaState(reading = reading.copy(playing = false)).claimWindowsKeys)
    }
}
