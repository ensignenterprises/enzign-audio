package com.ensignenterprises.audio.applemusic

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class MusicKitExpiryTest {
    @Test
    fun warnsBeforeExpiryAndTreatsMissingOrInvalidDatesAsExpired() {
        val day = 86400L
        val expiry = 180 * day
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$expiry}""".toByteArray())
        val token = "header.$payload.signature"
        assertEquals(MusicKitExpiry.CURRENT, musicKitExpiry(token, expiry - 31 * day))
        assertEquals(MusicKitExpiry.UPDATE_SOON, musicKitExpiry(token, expiry - 30 * day))
        assertEquals(MusicKitExpiry.EXPIRED, musicKitExpiry(token, expiry))
        for (invalid in listOf("", "a.b.c", "a.e30.c", "a.%.c")) {
            assertEquals(MusicKitExpiry.EXPIRED, musicKitExpiry(invalid, 0))
        }
    }
}
