@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal const val VOICE_RATE = 16_000
internal const val MIN_CLIP_SECONDS = 5
internal const val MAX_CLIP_SECONDS = 30

/** A failure whose message is written for the person making the voice. */
internal class VoiceProblem(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Mono speech at [VOICE_RATE], between -1 and 1. It only ever lives in memory. */
internal class VoiceClip(
    val samples: FloatArray,
    val shortened: Boolean = false,
) {
    val seconds get() = samples.size / VOICE_RATE

    fun checked(): VoiceClip {
        if (samples.size < MIN_CLIP_SECONDS * VOICE_RATE) {
            throw VoiceProblem("That’s too short. Use at least $MIN_CLIP_SECONDS seconds of speech.")
        }
        return this
    }
}

/** Fills up to [MAX_CLIP_SECONDS] from a device that never blocks. [read] returns how many samples it wrote. */
internal suspend fun collectSpeech(
    rate: Int,
    onElapsed: (Float) -> Boolean,
    read: (FloatArray) -> Int,
): FloatArray {
    val samples = FloatArray(MAX_CLIP_SECONDS * rate)
    val block = FloatArray(rate / 10)
    var count = 0
    var idle = 0
    while (count < samples.size && onElapsed(count.toFloat() / rate)) {
        currentCoroutineContext().ensureActive()
        val got = read(block)
        check(got >= 0) { "Microphone failed" }
        if (got == 0) {
            check(++idle < MAX_IDLE_READS) { "Microphone stopped" }
            delay(20)
        } else {
            idle = 0
            val kept = min(got, samples.size - count)
            block.copyInto(samples, count, 0, kept)
            count += kept
        }
    }
    onElapsed(count.toFloat() / rate)
    return resample(samples.copyOf(count), rate, VOICE_RATE)
}

/** Windowed-sinc conversion. It filters out what the lower rate can't hold, so speech doesn't alias. */
internal fun resample(
    samples: FloatArray,
    from: Int,
    to: Int,
): FloatArray {
    if (from == to || samples.isEmpty()) return samples
    val divisor = greatestDivisor(from, to)
    val up = to / divisor
    val down = from / divisor
    val cutoff = min(1.0, to.toDouble() / from) * 0.95
    val reach = ceil(LOBES / cutoff).toInt()
    val kernels = arrayOfNulls<FloatArray>(up)
    return FloatArray((samples.size.toLong() * up / down).toInt()) { index ->
        val place = index.toLong() * down
        val phase = (place % up).toInt()
        val kernel = kernels[phase] ?: sincKernel(phase.toDouble() / up, reach, cutoff).also { kernels[phase] = it }
        val first = (place / up).toInt() - reach + 1
        var sum = 0f
        for (tap in maxOf(0, -first) until min(kernel.size, samples.size - first)) {
            sum += samples[first + tap] * kernel[tap]
        }
        sum.coerceIn(-1f, 1f)
    }
}

private fun sincKernel(
    fraction: Double,
    reach: Int,
    cutoff: Double,
): FloatArray {
    val kernel =
        DoubleArray(2 * reach) { tap ->
            val x = tap - reach + 1 - fraction
            val angle = PI * x * cutoff
            val sinc = if (x == 0.0) 1.0 else sin(angle) / angle
            sinc * (1 + cos(PI * x / reach)) / 2
        }
    val total = kernel.sum()
    return FloatArray(kernel.size) { (kernel[it] / total).toFloat() }
}

private tailrec fun greatestDivisor(
    a: Int,
    b: Int,
): Int = if (b == 0) a else greatestDivisor(b, a % b)

private const val LOBES = 16
private const val MAX_IDLE_READS = 250
