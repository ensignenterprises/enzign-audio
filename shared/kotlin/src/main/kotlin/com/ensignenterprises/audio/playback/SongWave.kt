@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.playback

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.models.TrackWaveform
import kotlinx.coroutines.delay
import kotlin.math.pow

/**
 * The measured levels of one whole song. The server measures a minute at a time, so it fills in
 * as they arrive.
 */
@Stable
internal class SongWave {
    private val minutes = mutableStateMapOf<Int, List<Int>>()

    /** The server can't measure this song. */
    var unavailable by mutableStateOf(false)
        private set

    /**
     * Asks for the minute being heard first, then the rest in order. Minutes it already has are
     * not asked for again. The server measures for one device at a time, so a refused minute goes
     * to the back of the line, and one damaged minute doesn't cost the others.
     */
    suspend fun load(
        durationMs: Long,
        fromMs: Long,
        read: suspend (Long) -> TrackWaveform?,
    ) {
        if (unavailable || durationMs <= 0) return
        val last = ((durationMs - 1) / MINUTE_MS).toInt()
        val first = (fromMs / MINUTE_MS).toInt().coerceIn(0, last)
        val waiting = ArrayDeque(((first..last) + (0 until first)).filter { it !in minutes })
        val failures = mutableMapOf<Int, Int>()
        var misses = 0
        while (waiting.isNotEmpty() && misses < MAX_MISSES) {
            if (misses > 0) delay((RETRY_MS shl (misses - 1)).coerceAtMost(LONGEST_RETRY_MS))
            val minute = waiting.removeFirst()
            val samples = read(minute * MINUTE_MS)?.let { minuteOf(it, minute) }
            if (samples != null) {
                minutes[minute] = samples
                misses = 0
            } else {
                misses++
                val failed = failures.merge(minute, 1, Int::plus)
                if (failed != MAX_TRIES) waiting.addLast(minute)
            }
        }
        unavailable = minutes.isEmpty()
    }

    /** The level at a time from 0 to 1, or null where nothing is measured. */
    fun level(atMs: Long): Float? {
        val index = atMs.floorDiv(INTERVAL_MS)
        val sample = sample(index) ?: return null
        val next = sample(index + 1) ?: sample
        return (sample + (next - sample) * atMs.mod(INTERVAL_MS).toFloat() / INTERVAL_MS) / 255f
    }

    /** How far the sound at a time stands out from the two seconds on either side, from 0 to 1. */
    fun pulse(atMs: Long): Float {
        val now = level(atMs) ?: return 0f
        val near = (-2000L..2000L step 100L).mapNotNull { level(atMs + it) }
        val low = near.min()
        return ((now - low) / (near.max() - low).coerceAtLeast(0.18f)).coerceIn(0f, 1f)
    }

    /**
     * Bar heights from 0 to 1, or null where nothing is measured yet. They are relative to the
     * song's own loudest part, because most music is mastered to be loud throughout.
     */
    fun bars(
        durationMs: Long,
        count: Int = BARS,
    ): List<Float?> {
        val raw =
            List(count) { bar ->
                val from = bar * durationMs / count / INTERVAL_MS
                val until = ((bar + 1) * durationMs / count / INTERVAL_MS).coerceAtLeast(from + 1)
                val heard = (from until until).mapNotNull(::sample)
                if (heard.isEmpty()) null else (heard.average() * 0.7 + heard.max() * 0.3).toFloat() / 255f
            }
        val known = raw.filterNotNull()
        // The floor keeps a silent song flat.
        val high = (known.maxOrNull() ?: 0f).coerceAtLeast(0.02f)
        val low = minOf(known.minOrNull() ?: 0f, high * 0.6f)
        return raw.map { height -> height?.let { ((it - low) / (high - low)).pow(1.3f) } }
    }

    private fun sample(index: Long): Int? =
        if (index < 0) null else minutes[(index / PER_MINUTE).toInt()]?.getOrNull((index % PER_MINUTE).toInt())

    /** Leaves out the seconds that overlap the neighboring minutes. */
    private fun minuteOf(
        wave: TrackWaveform,
        minute: Int,
    ): List<Int>? {
        val before = minute * MINUTE_MS - wave.startMs
        val valid = wave.intervalMs.toLong() == INTERVAL_MS && wave.startMs >= 0 && before in 0L..2000L
        if (!valid || wave.levels.size > MAX_SAMPLES || wave.levels.any { it !in 0..255 }) return null
        return wave.levels.drop((before / INTERVAL_MS).toInt()).take(PER_MINUTE)
    }

    companion object {
        const val BARS = 60
        private const val MINUTE_MS = 60_000L
        private const val INTERVAL_MS = 50L
        private const val PER_MINUTE = 1200
        private const val MAX_SAMPLES = 1280

        /** For one minute, which may be damaged. */
        private const val MAX_TRIES = 3

        /** In a row, from a server that is busy or can't measure. */
        private const val MAX_MISSES = 5
        private const val RETRY_MS = 500L
        private const val LONGEST_RETRY_MS = 3_000L
    }
}

/** The waves of the last songs, so that opening the player again doesn't measure them again. Memory only. */
internal class SongWaves {
    private val songs = LinkedHashMap<String, SongWave>(16, 0.75f, true)

    /** Long mixes would take the server too many minutes to measure. */
    fun of(
        track: String,
        durationMs: Long,
    ): SongWave? {
        if (durationMs > LONGEST_MS) return null
        // One that failed gets another chance the next time the player opens.
        if (songs[track]?.unavailable == true) songs.remove(track)
        val wave = songs.getOrPut(track, ::SongWave)
        if (songs.size > KEPT) songs.remove(songs.keys.first())
        return wave
    }

    private companion object {
        const val LONGEST_MS = 20 * 60_000L
        const val KEPT = 12
    }
}
