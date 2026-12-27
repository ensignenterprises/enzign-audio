package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.TrackWaveform
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SongWaveTest {
    /** Two and a half minutes: quiet, then loud, then silent, with the server's two seconds of overlap. */
    private fun answer(start: Long): TrackWaveform {
        val from = (start - 2_000).coerceAtLeast(0)
        val until = minOf(start + 62_000, LENGTH)
        val levels =
            (from until until step 50).map { at ->
                when {
                    at < 60_000 -> 100
                    at < 120_000 -> 200
                    else -> 0
                }
            }
        return TrackWaveform(startMs = from, intervalMs = 50, levels = levels)
    }

    @Test
    fun startsWithTheMinuteBeingHeardAndMeasuresEachMinuteOnce() =
        runBlocking {
            val asked = mutableListOf<Long>()
            val wave = SongWave()
            val read: suspend (Long) -> TrackWaveform? = { asked += it; answer(it) }
            wave.load(LENGTH, 65_000, read)
            wave.load(LENGTH, 0, read)
            assertEquals(listOf(60_000L, 120_000L, 0L), asked)
        }

    @Test
    fun alignsOverlappingMinutesAndNeverInventsSound() =
        runBlocking {
            val wave = SongWave()
            wave.load(LENGTH, 0) { start -> answer(start) }
            assertEquals(100 / 255f, requireNotNull(wave.level(59_900)), 0.001f)
            assertEquals(150 / 255f, requireNotNull(wave.level(59_975)), 0.001f)
            assertEquals(200 / 255f, requireNotNull(wave.level(60_000)), 0.001f)
            assertNull(wave.level(-1))
            assertNull(wave.level(LENGTH))
        }

    @Test
    fun barsFollowTheSongsOwnLoudness() =
        runBlocking {
            val wave = SongWave()
            assertEquals(List(5) { null }, wave.bars(LENGTH, 5))
            wave.load(LENGTH, 0) { start -> answer(start) }
            val bars = wave.bars(LENGTH, 5).map(::requireNotNull)
            assertEquals(1f, bars[2], 0.001f)
            assertTrue(bars[0] in 0.2f..0.6f)
            assertEquals(0f, bars[4], 0.001f)
        }

    @Test
    fun aSilentSongIsFlat() =
        runBlocking {
            val wave = SongWave()
            wave.load(1_000, 0) { TrackWaveform(0, 50, List(20) { 0 }) }
            assertEquals(listOf(0f, 0f), wave.bars(1_000, 2))
            assertEquals(0f, wave.pulse(500), 0f)
        }

    @Test
    fun aBusyServerIsAskedAgainAndOneThatCannotMeasureGivesUp() =
        runBlocking {
            var tries = 0
            val busy = SongWave()
            busy.load(30_000, 0) { start -> if (++tries < 2) null else answer(start) }
            assertFalse(busy.unavailable)
            assertEquals(2, tries)

            val waves = SongWaves()
            val refused = requireNotNull(waves.of("song", 30_000))
            refused.load(30_000, 0) { null }
            assertTrue(refused.unavailable)
            assertNotSame(refused, waves.of("song", 30_000))
        }

    @Test
    fun oneDamagedMinuteDoesNotCostTheOthers() =
        runBlocking {
            val asked = mutableListOf<Long>()
            val wave = SongWave()
            wave.load(LENGTH, 60_000) { start ->
                asked += start
                if (start == 60_000L) null else answer(start)
            }
            assertEquals(listOf(60_000L, 120_000L, 0L, 60_000L, 60_000L), asked)
            assertFalse(wave.unavailable)
            assertEquals(100 / 255f, requireNotNull(wave.level(30_000)), 0.001f)
            assertNull(wave.level(90_000))
        }

    @Test
    fun aServerThatCannotMeasureIsNotAskedForEveryMinute() =
        runBlocking {
            var asked = 0
            val wave = SongWave()
            wave.load(15 * 60_000L, 0) {
                asked++
                null
            }
            assertEquals(5, asked)
            assertTrue(wave.unavailable)
        }

    @Test
    fun keepsRecentSongsAndLeavesOutLongMixes() {
        val waves = SongWaves()
        val first = waves.of("0", 1_000)
        for (song in 1..11) waves.of("$song", 1_000)
        assertSame(first, waves.of("0", 1_000))
        waves.of("12", 1_000)
        assertSame(first, waves.of("0", 1_000))
        assertNull(waves.of("mix", 3_600_000))
    }

    @Test
    fun rejectsAnAnswerForAnotherTime() =
        runBlocking {
            val wave = SongWave()
            wave.load(30_000, 0) { TrackWaveform(60_000, 50, listOf(255)) }
            assertTrue(wave.unavailable)
            assertNull(wave.level(0))
        }

    private companion object {
        const val LENGTH = 150_000L
    }
}
