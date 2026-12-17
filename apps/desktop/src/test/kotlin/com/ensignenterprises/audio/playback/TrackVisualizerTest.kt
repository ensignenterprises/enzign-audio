package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.TrackWaveform
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackVisualizerTest {
    @Test
    fun alignsMeasuredSamplesToMediaTimeAndNeverInventsDataAcrossWindows() {
        val wave = TrackWaveform(startMs = 60_000L, intervalMs = 50, levels = listOf(0, 255, 0))
        assertEquals(0f, wave.levelAt(59_999), 0f)
        assertEquals(0.5f, wave.levelAt(60_025), 0.001f)
        assertEquals(1f, wave.levelAt(60_050), 0f)
        assertEquals(0f, wave.levelAt(60_100), 0f)
        assertEquals(0f, wave.levelAt(120_000), 0f)
    }
}
