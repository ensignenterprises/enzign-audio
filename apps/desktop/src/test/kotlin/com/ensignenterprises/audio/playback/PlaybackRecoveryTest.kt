package com.ensignenterprises.audio.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {
    @Test
    fun shortBurstsDoNotReplenishAnInterruptedPlaybackBudget() {
        val recovery = PlaybackRecovery()
        assertEquals(1000L, recovery.retryDelayMs())
        assertFalse(recovery.stalled(1000, 8000, advancing = true))
        assertFalse(recovery.stalled(2000, 9000, advancing = true))
        assertFalse(recovery.stalled(21_999, 9000, advancing = false))
        assertTrue(recovery.stalled(22_000, 9000, advancing = false))
        assertEquals(2000L, recovery.retryDelayMs())
        assertEquals(4000L, recovery.retryDelayMs())
        assertNull(recovery.retryDelayMs())
    }

    @Test
    fun sustainedPlaybackClearsTheRetryBudgetAndPauseDisarmsTheWatchdog() {
        val recovery = PlaybackRecovery()
        assertEquals(1000L, recovery.retryDelayMs())
        for (second in 0..10) {
            val now = second * 1000L
            assertFalse(recovery.stalled(now, 3300 + now, advancing = true))
        }
        recovery.suspendWatch()
        assertFalse(recovery.stalled(400_000, 13_300, advancing = false))
        assertEquals(1000L, recovery.retryDelayMs())
    }

    @Test
    fun accessErrorsAndMissingFilesAreTerminal() {
        assertFalse(transientMediaStatus(401))
        assertFalse(transientMediaStatus(403))
        assertFalse(transientMediaStatus(404))
        assertTrue(transientMediaStatus(408))
        assertTrue(transientMediaStatus(429))
        assertTrue(transientMediaStatus(503))
    }
}
