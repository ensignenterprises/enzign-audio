package com.ensignenterprises.audio.playlists

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistOrderTest {
    private val ids = listOf("a", "b", "c", "d")

    @Test
    fun movesOneItemUpOrDown() {
        assertEquals(listOf("b", "a", "c", "d"), ids.moved(1, 0))
        assertEquals(listOf("a", "c", "b", "d"), ids.moved(1, 2))
        assertEquals(listOf("b", "c", "d", "a"), ids.moved(0, 3))
    }

    @Test
    fun ignoresMovesOffTheEnds() {
        assertEquals(ids, ids.moved(0, -1))
        assertEquals(ids, ids.moved(3, 4))
        assertEquals(ids, ids.moved(2, 2))
    }
}
