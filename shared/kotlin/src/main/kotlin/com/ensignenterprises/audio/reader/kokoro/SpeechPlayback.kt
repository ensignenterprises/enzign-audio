@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException

private const val STEP_MS = 8L
private const val STALLED_STEPS = 250

/** How much an output needs before it starts. Silence fills it up while the next piece is prepared. */
internal const val SPEECH_CUSHION = KOKORO_RATE / 4
private const val PATIENCE = 8 * KOKORO_RATE

/** An audio device at 24 kHz mono that stays open for a whole reading. */
internal interface SpeechOutput : Closeable {
    /** Takes what fits without waiting, and returns how many samples that was. */
    fun write(
        samples: FloatArray,
        from: Int,
    ): Int

    /** Samples heard since the output opened. */
    fun heard(): Long
}

/** Speech that arrives piece by piece. */
internal interface SpeechSource {
    /** The next piece, or null when none is ready yet. */
    fun next(): PacedSpeech?

    /** Nothing more will come. */
    val ended: Boolean
}

internal class SpeechTooSlow : IOException("Synthesis cannot keep up")

internal fun interface SpeechPlayback {
    /** Plays [source] to its end, or until [heard] returns false for a word that starts. */
    suspend fun play(
        source: SpeechSource,
        heard: (WordStart) -> Boolean,
    )
}

/** Keeps device work on one background thread and reports words on the caller's. */
internal fun streamingPlayback(
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    open: () -> SpeechOutput,
): SpeechPlayback =
    SpeechPlayback { source, heard ->
        val caller = currentCoroutineContext().minusKey(Job)
        withContext(dispatcher) {
            open().use { output ->
                SpeechStream(output, source).play { word -> withContext(caller) { heard(word) } }
            }
        }
    }

/** One unbroken stream. Opening a device for every piece would add a halt between them. */
private class SpeechStream(
    private val output: SpeechOutput,
    private val source: SpeechSource,
) {
    private class Mark(
        val at: Long,
        val word: WordStart,
    )

    private val marks = ArrayDeque<Mark>()
    private val silence = FloatArray(SPEECH_CUSHION)
    private var piece: FloatArray? = null
    private var taken = 0
    private var written = 0L
    private var speechEnd = 0L
    private var spoken = 0L
    private var waited = 0L
    private var lastHead = -1L
    private var stalled = 0

    suspend fun play(heard: suspend (WordStart) -> Boolean) {
        while (true) {
            fill()
            val head = output.heard()
            while (marks.isNotEmpty() && marks.first().at <= head) {
                if (!heard(marks.removeFirst().word)) return
            }
            if (piece == null && source.ended && head >= speechEnd) return
            checkProgress(head)
            delay(STEP_MS)
        }
    }

    private fun fill() {
        while (true) {
            val current = piece ?: source.next()?.also(::begin)?.samples
            if (current == null) {
                rest()
                return
            }
            val count = output.write(current, taken)
            taken += count
            written += count
            spoken += count
            if (taken < current.size) return
            piece = null
            speechEnd = written
        }
    }

    private fun begin(next: PacedSpeech) {
        piece = next.samples
        taken = 0
        next.words.forEach { marks += Mark(written + it.sample, it) }
    }

    private fun rest() {
        if (spoken == 0L || written - output.heard() >= SPEECH_CUSHION) return
        val count = output.write(silence, 0)
        written += count
        if (!source.ended) waited += count
        // A phone may need a moment to get ahead, and the other voice sounds much worse. But not all the time.
        if (waited > PATIENCE && waited * 4 > spoken) throw SpeechTooSlow()
    }

    private fun checkProgress(head: Long) {
        stalled = if (head == lastHead && written > head) stalled + 1 else 0
        check(stalled < STALLED_STEPS) { "Reader audio stopped advancing" }
        lastHead = head
    }
}
