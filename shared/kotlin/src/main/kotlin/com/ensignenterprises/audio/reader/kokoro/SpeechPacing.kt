@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal const val KOKORO_RATE = 24_000
private const val FRAME_SAMPLES = 600
internal const val MAX_AUDIO_SAMPLES = 90 * KOKORO_RATE
private const val HOP = KOKORO_RATE / 200
private const val FADE = KOKORO_RATE / 250

/** Rests in milliseconds: what is left of a pause the model made, and the least it may be. */
private enum class Pause(
    val least: Int,
    val most: Int,
) {
    NONE(0, 90),
    CLAUSE(0, 260),
    SENTENCE(350, 450),
    PARAGRAPH(650, 750),
    HEADING(1000, 1100),
}

/** The model sometimes rests this long between two words with nothing between them. */
private const val STRAY = 150
private const val CUT_CLAUSE = 200
private const val EDGE_BEFORE = 30

/** The token lengths run about this far behind the sound. */
private const val LAG = 50
private const val EDGE_AFTER = 60

/** The model's sound for a piece, with the length of each token in frames of 25 ms and the seconds it took to make. */
internal class RawSpeech(
    val samples: FloatArray,
    val frames: LongArray,
    val took: Double = 0.0,
) {
    init {
        require(samples.isNotEmpty() && samples.size <= MAX_AUDIO_SAMPLES && samples.all(Float::isFinite))
        require(frames.all { it in 0..(MAX_AUDIO_SAMPLES / FRAME_SAMPLES).toLong() })
        require(frames.sum() * FRAME_SAMPLES == samples.size.toLong())
    }
}

internal data class WordStart(
    val sample: Int,
    val offset: Int,
)

internal class PacedSpeech(
    val samples: FloatArray,
    val words: List<WordStart>,
    val took: Double = 0.0,
)

/**
 * Sets every rest from the punctuation. The model surrounds each piece with most of a second of silence and now and
 * then stops between two words, which listeners hear as a halt in the middle of a sentence.
 */
internal fun paceSpeech(
    speech: RawSpeech,
    piece: SpeechPiece,
    tokens: SpeechTokens,
    speed: Float,
): PacedSpeech = SpeechPacing(speech, piece, tokens, speed).pace()

private class SpeechPacing(
    private val speech: RawSpeech,
    private val piece: SpeechPiece,
    private val tokens: SpeechTokens,
    private val speed: Float,
) {
    private class Run(
        val from: Int,
        val until: Int,
    ) {
        val length get() = until - from
    }

    private class Edit(
        val run: Run,
        val length: Int,
    )

    private val samples = speech.samples
    private val starts = IntArray(speech.frames.size + 1)
    private val said = piece.indices.filter { !tokens.spans[it].isEmpty() }

    init {
        require(speech.frames.size == tokens.ids.size)
        speech.frames.forEachIndexed { index, frames ->
            starts[index + 1] = starts[index] + frames.toInt() * FRAME_SAMPLES
        }
    }

    fun pace(): PacedSpeech {
        val quiet = quietHops()
        val first = quiet.indexOfFirst { !it }
        if (first < 0 || said.isEmpty()) return PacedSpeech(FloatArray(0), emptyList(), speech.took)
        val begin = max(0, first * HOP - span(EDGE_BEFORE))
        val end = min(samples.size, (quiet.indexOfLast { !it } + 1) * HOP + span(EDGE_AFTER))
        val edits = edits(runs(quiet).filter { it.from > begin && it.until < end })
        val output = PacedOutput(samples, begin, end, finalRest())
        edits.forEach { output.rest(it.run.from, it.run.until, it.length) }
        val paced = output.finish()
        var last = 0
        val words =
            said.map { index ->
                last = max(last, output.position(starts[tokens.spans[index].first] - span(LAG)))
                WordStart(min(last, paced.size - 1), piece[index].offset)
            }
        return PacedSpeech(paced, words, speech.took)
    }

    private fun span(milliseconds: Int) = milliseconds * (KOKORO_RATE / 1000)

    /** Rests shorten as the voice speeds up. */
    private fun rest(milliseconds: Int) = (span(milliseconds) / speed).toInt()

    private fun finalRest(): Int {
        val last = piece.last().rest
        val wanted = if (last == Rest.CLAUSE) CUT_CLAUSE else Pause.entries[last.ordinal].least
        return max(0, rest(wanted) - span(EDGE_BEFORE + EDGE_AFTER))
    }

    private fun quietHops(): BooleanArray {
        val levels =
            FloatArray(samples.size / HOP) { hop ->
                var sum = 0f
                for (index in hop * HOP until (hop + 1) * HOP) sum += samples[index] * samples[index]
                sqrt(sum / HOP)
            }
        // 35 dB below the loudest moment.
        val threshold = max((levels.maxOrNull() ?: 0f) * 0.0178f, 0.0008f)
        return BooleanArray(levels.size) { levels[it] < threshold }
    }

    private fun runs(quiet: BooleanArray): List<Run> {
        val runs = mutableListOf<Run>()
        var start = -1
        for (hop in 0..quiet.size) {
            val silent = hop < quiet.size && quiet[hop]
            if (silent && start < 0) start = hop
            if (!silent && start >= 0) {
                runs += Run(start * HOP, hop * HOP)
                start = -1
            }
        }
        return runs
    }

    private fun edits(runs: List<Run>): List<Edit> =
        said
            .zipWithNext()
            .mapNotNull { (word, next) ->
                // Token lengths are only roughly in step with the sound.
                val from = starts[tokens.spans[word].last + 1] - span(80)
                val until = starts[tokens.spans[next].first] + span(80)
                val run = runs.filter { it.from < until && it.until > from }.maxByOrNull(Run::length)
                run?.to((word until next).maxOf { piece[it].rest })
            }
            // Next to a word as short as "it", two joins can find the same pause. The longer rest owns it.
            .groupBy({ it.first }, { it.second })
            .map { (run, rests) -> Edit(run, wanted(run.length, rests.max())) }
            .filter { it.length != it.run.length }

    private fun wanted(
        length: Int,
        rest: Rest,
    ): Int {
        val pause = Pause.entries[rest.ordinal]
        if (rest == Rest.NONE && length <= rest(STRAY)) return length
        return length.coerceIn(rest(pause.least), rest(pause.most))
    }
}

/** Copies speech while shortening or lengthening the quiet parts, and remembers where each sample went. */
private class PacedOutput(
    private val samples: FloatArray,
    private val begin: Int,
    private val end: Int,
    private val tail: Int,
) {
    /** From [from] on, samples are played [by] later than they were. Those since [cut] are gone. */
    private class Move(
        val cut: Int,
        val from: Int,
        val by: Int,
    )

    private val parts = mutableListOf<FloatArray>()
    private val moves = mutableListOf<Move>()
    private var from = begin
    private var written = 0

    fun rest(
        start: Int,
        until: Int,
        length: Int,
    ) {
        val kept = min(length, until - start) / 2
        copy(start + kept)
        add(FloatArray(max(0, length - 2 * kept)))
        from = until - kept
        moves += Move(start + kept, from, written - (from - begin))
    }

    fun finish(): FloatArray {
        copy(end)
        add(FloatArray(tail))
        val result = FloatArray(written)
        var at = 0
        for (part in parts) {
            part.copyInto(result, at)
            at += part.size
        }
        return result
    }

    fun position(sample: Int): Int {
        val move = moves.lastOrNull { it.cut <= sample } ?: return max(0, sample - begin)
        return max(sample, move.from) - begin + move.by
    }

    /** Copies up to [until], fading both ends so that a cut never clicks. */
    private fun copy(until: Int) {
        val part = samples.copyOfRange(from, until)
        val fade = min(FADE, part.size / 2)
        for (index in 0 until fade) {
            val gain = index / fade.toFloat()
            part[index] *= gain
            part[part.size - 1 - index] *= gain
        }
        add(part)
    }

    private fun add(part: FloatArray) {
        parts += part
        written += part.size
    }
}
