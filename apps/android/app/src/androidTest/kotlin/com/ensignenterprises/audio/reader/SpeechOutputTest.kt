package com.ensignenterprises.audio.reader

import android.os.SystemClock
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.PacedSpeech
import com.ensignenterprises.audio.reader.kokoro.SpeechSource
import com.ensignenterprises.audio.reader.kokoro.WordStart
import com.ensignenterprises.audio.reader.kokoro.streamingPlayback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real audio track, with silence instead of speech. */
class SpeechOutputTest {
    @Test
    fun shortAndLatePiecesPlayThroughOneTrackInTime() =
        runBlocking {
            // The first piece is shorter than the track's buffer, and the third arrives late.
            val lengths = listOf(0.1, 1.0, 1.0)
            val heard = mutableListOf<Pair<Int, Long>>()
            val begun = SystemClock.elapsedRealtime()
            streamingPlayback { AndroidSpeechOutput() }.play(pieces(lengths, lateMs = 1_500)) {
                heard.add(it.offset to SystemClock.elapsedRealtime() - begun)
            }
            val finished = SystemClock.elapsedRealtime() - begun
            assertEquals(listOf(0, 1, 2), heard.map { it.first })
            val (first, second, third) = heard.map { it.second }
            // The system takes a first helping of the track early, so this can be almost at once, but never stuck.
            assertTrue("$heard", second - first in 0..400)
            assertTrue("$heard", third in 1_400..2_300)
            assertTrue("$heard, $finished", finished - third in 900..1_700)
        }

    @Test
    fun stoppingAtAWordReturnsAtOnce() =
        runBlocking {
            val begun = SystemClock.elapsedRealtime()
            streamingPlayback { AndroidSpeechOutput() }.play(pieces(listOf(0.5, 30.0), lateMs = 0)) { it.offset == 0 }
            assertTrue(SystemClock.elapsedRealtime() - begun < 3_000)
        }

    private fun pieces(
        seconds: List<Double>,
        lateMs: Long,
    ) = object : SpeechSource {
        private val ready = SystemClock.elapsedRealtime() + lateMs
        private var next = 0
        override val ended get() = next == seconds.size

        override fun next(): PacedSpeech? {
            if (ended || next == seconds.lastIndex && SystemClock.elapsedRealtime() < ready) return null
            return PacedSpeech(FloatArray((seconds[next] * KOKORO_RATE).toInt()), listOf(WordStart(0, next++)))
        }
    }
}
