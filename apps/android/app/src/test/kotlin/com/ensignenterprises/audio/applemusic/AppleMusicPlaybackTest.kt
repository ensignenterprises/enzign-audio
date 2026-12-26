package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleMusicPlaybackTest {
    private val musicKit = FakeMusicKit()
    private val audible = AudibleOwner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val playback = AppleMusicPlayback(musicKit, audible, scope)
    private val album = AppleMusicItem("l.1", AppleMusicKind.ALBUM, "Album", "Band", null, "1440")
    private val phase get() = playback.nowPlaying.value?.phase

    @After
    fun close() = scope.cancel()

    @Test
    fun playingClaimsTheSpeakerAndAnotherClaimPausesIt() {
        assertTrue(playback.play(album))
        assertEquals(listOf(AppleMusicKind.ALBUM to "1440"), musicKit.played)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertEquals(0, musicKit.pauses)

        audible.claim(AudibleSource.LIBRARY)
        assertEquals(1, musicKit.pauses)
        assertEquals(AppleMusicPhase.Paused, phase)

        playback.togglePause()
        assertEquals(1, musicKit.resumes)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertEquals(AppleMusicPhase.Starting, phase)
    }

    @Test
    fun itemsWithoutACatalogueIdDoNotPlay() {
        assertFalse(playback.play(album.copy(catalogId = null)))
        assertTrue(musicKit.played.isEmpty())
        assertEquals(null, audible.claims.value)
    }

    @Test
    fun itOnlySaysPlayingOnceMusicKitPlays() {
        playback.play(album)
        assertEquals(AppleMusicPhase.Starting, phase)
        // The previous item stopping doesn't pause the new one.
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Starting, phase)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Paused, phase)
    }

    @Test
    fun anErrorAfterMusicKitAcceptedTheItemIsShownAndCanBeRetried() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.SUBSCRIPTION, 10))
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.SUBSCRIPTION, 10), phase)
        playback.togglePause()
        assertEquals(2, musicKit.played.size)
        assertEquals(AppleMusicPhase.Starting, phase)
    }

    @Test
    fun aDeviceMusicKitCannotRunOnIsExplained() {
        musicKit.starts = false
        playback.play(album)
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.UNSUPPORTED, null), phase)
    }

    @Test
    fun aConnectionMusicKitRetriesIsNotAFailureYet() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.NETWORK, 1, retrying = true))
        assertEquals(AppleMusicPhase.Starting, phase)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
    }

    @Test
    fun silenceEndsInAFailure() {
        val impatient = AppleMusicPlayback(musicKit, audible, scope, startLimitMillis = 50)
        impatient.play(album)
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.UNKNOWN, null), settled(impatient))
    }

    @Test
    fun aMissedPlayingEventIsNotAFailure() {
        val impatient = AppleMusicPlayback(musicKit, audible, scope, startLimitMillis = 50)
        impatient.play(album)
        musicKit.audible = true
        assertEquals(AppleMusicPhase.Playing, settled(impatient))
    }

    private fun settled(playback: AppleMusicPlayback) =
        runBlocking {
            withTimeout(WAIT_MILLIS) { playback.nowPlaying.first { it?.phase != AppleMusicPhase.Starting } }?.phase
        }

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
