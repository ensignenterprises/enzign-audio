package com.ensignenterprises.audio.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PkceTest {
    @Test
    fun theChallengeIsTheS256OfTheVerifier() {
        // RFC 7636, appendix B.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun verifiersAreLongRandomAndUseOnlyUnreservedCharacters() {
        val first = Pkce.create()
        val second = Pkce.create()
        assertNotEquals(first.verifier, second.verifier)
        // RFC 7636 allows 43 to 128 characters from [A-Z a-z 0-9 - . _ ~].
        listOf(first, second).forEach {
            assertTrue(it.verifier.length in 43..128)
            assertTrue(it.verifier.matches(Regex("[A-Za-z0-9._~-]+")))
            assertEquals(Pkce.challengeFor(it.verifier), it.challenge)
        }
    }

    @Test
    fun eachSignInHasItsOwnState() {
        assertNotEquals(PendingSignIn.create().state, PendingSignIn.create().state)
        assertTrue(PendingSignIn.create().state.length >= 43)
    }
}
