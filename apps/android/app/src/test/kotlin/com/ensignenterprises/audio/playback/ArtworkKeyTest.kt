package com.ensignenterprises.audio.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkKeyTest {
    @Test
    fun prefersTheCollectionCoverAcrossTracksAndParts() {
        assertEquals("book/b", artworkKey("t", "a", "b"))
        assertEquals("album/a", artworkKey("t", "a", null))
        assertEquals("track/t", artworkKey("t", null, null))
    }
}
