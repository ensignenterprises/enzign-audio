package com.ensignenterprises.audio.reader.kokoro

import org.junit.Assert.assertThrows
import org.junit.Test

class VoiceEncoderTest {
    @Test
    fun rejectUnusableAudioBeforeLoadingTheModel() {
        listOf(
            FloatArray(79_999) { 0.1f },
            FloatArray(480_001) { 0.1f },
            FloatArray(80_000),
            FloatArray(80_000) { Float.NaN },
            FloatArray(80_000) { -1f },
        ).forEach { clip ->
            assertThrows(IllegalArgumentException::class.java) { VoiceEncoder.checkRecording(clip) }
        }
    }
}
