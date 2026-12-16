package com.ensignenterprises.audio.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackLevelTest {
    @Test
    fun gainIsBoundedAndNeverAmplifies() {
        assertEquals(0.501f, trackMultiplier(-6.0), 0.001f)
        assertEquals(0.063f, trackMultiplier(-100.0), 0.001f)
        assertEquals(1f, trackMultiplier(8.0))
        assertEquals(1f, trackMultiplier(Double.NaN))
    }
}
