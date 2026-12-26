@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import java.nio.ByteBuffer
import kotlin.math.min

/** Interleaved little-endian samples from an untrusted file or a platform decoder. */
internal data class PcmFormat(
    val floating: Boolean,
    val channels: Int,
    val rate: Int,
    val sampleBytes: Int,
) {
    val frameBytes get() = channels * sampleBytes
    val supported: Boolean
        get() {
            val encoding = if (floating) sampleBytes == 4 || sampleBytes == 8 else sampleBytes in 1..4
            return encoding && channels in 1..8 && rate in 8_000..192_000
        }
}

/** Mixes up to [MAX_CLIP_SECONDS] of audio to mono, holding no more than that in memory. */
internal class PcmClip(
    private val format: PcmFormat,
    expectedFrames: Long = Long.MAX_VALUE,
) {
    private val mono = FloatArray(min(expectedFrames, MAX_CLIP_SECONDS.toLong() * format.rate).toInt())
    private var count = 0
    val space get() = mono.size - count

    /** Adds [frames] frames starting at the byte [start], and returns how many of them fitted. */
    fun add(
        values: ByteBuffer,
        start: Int,
        frames: Int,
    ): Int {
        val fitting = min(frames, space)
        for (frame in 0 until fitting) mono[count++] = mix(values, start + frame * format.frameBytes)
        return fitting
    }

    fun finish(shortened: Boolean) = VoiceClip(resample(mono.copyOf(count), format.rate, VOICE_RATE), shortened)

    private fun mix(
        values: ByteBuffer,
        start: Int,
    ): Float {
        var sum = 0.0
        for (channel in 0 until format.channels) sum += sample(values, start + channel * format.sampleBytes)
        val mixed = (sum / format.channels).toFloat()
        if (!mixed.isFinite()) throw VoiceProblem(DAMAGED_AUDIO)
        return mixed.coerceIn(-1f, 1f)
    }

    private fun sample(
        values: ByteBuffer,
        at: Int,
    ): Double =
        when {
            format.floating && format.sampleBytes == 8 -> values.getDouble(at)
            format.floating -> values.getFloat(at).toDouble()
            format.sampleBytes == 1 -> ((values.get(at).toInt() and 0xFF) - 128) / 128.0
            format.sampleBytes == 2 -> values.getShort(at) / 32_768.0
            format.sampleBytes == 3 ->
                ((values.getShort(at).toInt() and 0xFFFF) or (values.get(at + 2).toInt() shl 16)) / 8_388_608.0
            else -> values.getInt(at) / 2_147_483_648.0
        }
}

internal const val DAMAGED_AUDIO = "This recording is damaged or incomplete."
