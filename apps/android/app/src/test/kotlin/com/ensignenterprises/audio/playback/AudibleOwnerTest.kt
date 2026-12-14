package com.ensignenterprises.audio.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudibleOwnerTest {
    @Test
    fun theLatestClaimOwnsTheSpeakerAndRepeatsStillCount() {
        val owner = AudibleOwner()
        assertNull(owner.claims.value)
        owner.claim(AudibleSource.SPOTIFY)
        owner.claim(AudibleSource.SPOTIFY)
        assertEquals(AudibleClaim(AudibleSource.SPOTIFY, 2), owner.claims.value)
        owner.claim(AudibleSource.LIBRARY)
        assertEquals(AudibleSource.LIBRARY, owner.claims.value?.source)
    }

    @Test
    fun ourPlayerClaimsTheSpeakerOnlyWhenAskedToPlay() {
        val owner = AudibleOwner()
        val listener = LibraryClaim(owner)
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertNull(owner.claims.value)
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(AudibleSource.LIBRARY, owner.claims.value?.source)
    }
}
