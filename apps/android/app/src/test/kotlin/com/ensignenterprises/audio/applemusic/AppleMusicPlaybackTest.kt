package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    @Test
    fun playingClaimsTheSpeakerAndAnotherClaimPausesIt() {
        assertTrue(playback.play(album))
        assertEquals(listOf(AppleMusicKind.ALBUM to "1440"), musicKit.played)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertEquals(0, musicKit.pauses)

        audible.claim(AudibleSource.LIBRARY)
        assertEquals(1, musicKit.pauses)
        assertTrue(playback.nowPlaying.value!!.paused)

        playback.togglePause()
        assertEquals(1, musicKit.resumes)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertFalse(playback.nowPlaying.value!!.paused)
    }

    @Test
    fun itemsWithoutACatalogueIdDoNotPlay() {
        assertFalse(playback.play(album.copy(catalogId = null)))
        assertTrue(musicKit.played.isEmpty())
        assertEquals(null, audible.claims.value)
    }
}
