package com.ensignenterprises.audio.applemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class AppleMusicArtistTest {
    private fun places(vararg credits: String): Map<String, List<Int>> =
        credits.toList().appleMusicArtists().associate { it.name to it.positions }

    @Test
    fun artistsAreListedByNameWithTheirSongsInOrder() {
        val artists = listOf("Cleo", "ana", "Ben", "Ana ", "").appleMusicArtists()
        assertEquals(listOf("ana", "Ben", "Cleo"), artists.map { it.name })
        assertEquals(listOf(1, 3), artists.first().positions)
    }

    @Test
    fun aSharedCreditAlsoCountsForAnArtistCreditedAlone() {
        val expected =
            mapOf(
                "Ana" to listOf(0, 1, 2, 3),
                "Ana & Ben" to listOf(1),
                "Cleo, Ana & Ben" to listOf(2),
                "Cleo feat. Ana" to listOf(3),
            )
        assertEquals(expected, places("Ana", "Ana & Ben", "Cleo, Ana & Ben", "Cleo feat. Ana"))
    }

    @Test
    fun aBandWithAnAmpersandStaysWhole() {
        val expected = mapOf("Salt & Stone" to listOf(0, 1), "Wind, Sand & Sea" to listOf(2))
        assertEquals(expected, places("Salt & Stone", "Salt & Stone", "Wind, Sand & Sea"))
    }
}
