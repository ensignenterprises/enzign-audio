@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.NarrationPassage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.min

// The voice works ahead in bursts, so that a busy moment is never heard and the phone can rest in between.
private const val FULL = 60 * KOKORO_RATE
private const val REFILL = 40 * KOKORO_RATE
private const val WARM = 20 * KOKORO_RATE

// A device that needs less than this part of a second for a second of speech is never behind.
private const val QUICK = 0.3
private const val HEAD_START = 6.0

/**
 * Whether a reading can start with [ready] seconds of speech that took [took] seconds to make. A slow device first gets
 * a little ahead, because a wait after the first sentence sounds like a halt.
 */
internal fun canStart(
    ready: Double,
    took: Double,
): Boolean = ready > 0 && ready >= min(HEAD_START, (took / ready - QUICK) * 20)

internal enum class Heat { COOL, WARM, HOT }

internal class SpeechTooHot : Exception()

/** A passage in another language, which a system voice reads. */
internal class ForeignPassage(
    val passage: NarrationPassage,
    val start: Int,
    val language: String,
)

/** Prepares speech ahead of the listener and hands it over piece by piece. */
internal class SpeechQueue(
    scope: CoroutineScope,
    private val script: SpeechScript,
    private val heat: () -> Heat,
    private val hasVoice: suspend (String) -> Boolean,
    private val words: (String) -> List<SpeechWord>,
    private val render: suspend (SpeechPiece) -> PacedSpeech,
) : SpeechSource {
    private sealed interface Item {
        class Ready(
            val speech: PacedSpeech,
        ) : Item

        class Foreign(
            val passage: ForeignPassage,
        ) : Item

        class Failed(
            val error: Throwable,
        ) : Item
    }

    private class Upcoming(
        val passage: NarrationPassage,
        val start: Int,
        val language: String?,
    ) {
        /** Without a voice of its own, a French sentence sounds better in the natural voice than not at all. */
        suspend fun foreign(hasVoice: suspend (String) -> Boolean): ForeignPassage? =
            language
                ?.takeIf { hasVoice(it) || needsItsOwnVoice(passage.unread) }
                ?.let { ForeignPassage(passage, start, it) }
    }

    private val items = Channel<Item>(Channel.UNLIMITED)
    private val reserve = MutableStateFlow(0)
    private var upcoming = take()
    private val reached = Channel<Unit>(Channel.CONFLATED)
    private var held: Item? = null
    private var finished = false
    private var took = 0.0

    @Volatile private var started = false

    /** Set when playback reached a passage for another voice. */
    var foreign: ForeignPassage? = null
        private set
    private val work =
        scope.launch(Dispatchers.Default) {
            val result = runCatching { prepare() }
            result.exceptionOrNull()?.let { items.trySend(Item.Failed(it)) }
            items.close()
            started = true
        }

    override val ended: Boolean get() = foreign != null || peek() == null && finished

    override fun next(): PacedSpeech? =
        when (val item = if (started) peek() else null) {
            null -> null
            is Item.Ready -> {
                held = null
                reserve.update { it - item.speech.samples.size }
                item.speech
            }
            is Item.Foreign -> {
                if (foreign == null) reached.trySend(Unit)
                foreign = item.passage
                null
            }
            is Item.Failed -> throw item.error
        }

    /** Continues after the other voice has finished. */
    fun resume() {
        held = null
        foreign = null
    }

    suspend fun stop() = work.cancelAndJoin()

    fun cancel() = work.cancel()

    private fun peek(): Item? {
        if (held == null) {
            val result = items.tryReceive()
            finished = result.isClosed
            held = result.getOrNull()
        }
        return held
    }

    private fun take(): Upcoming? {
        val (passage, start) = script.next() ?: return null
        return Upcoming(passage, start, passage.language())
    }

    private suspend fun prepare() {
        while (upcoming != null) {
            val next = checkNotNull(upcoming)
            val foreign = next.foreign(hasVoice)
            if (foreign != null) {
                items.send(Item.Foreign(foreign))
                upcoming = take()
                started = true
                // These take no room in the reserve, so a whole book of them would be read ahead.
                reached.receive()
            } else {
                upcoming = Upcoming(next.passage, next.start, null)
                speechPlan(english()).forEach { speak(it) }
            }
        }
    }

    private suspend fun speak(piece: SpeechPiece) {
        awaitRoom()
        currentCoroutineContext().ensureActive()
        val speech = render(piece)
        reserve.update { it + speech.samples.size }
        items.send(Item.Ready(speech))
        took += speech.took
        if (!started) started = canStart(reserve.value.toDouble() / KOKORO_RATE, took)
    }

    /** The words up to the next passage in another language. */
    private fun english(): Sequence<SpeechWord> =
        sequence {
            while (true) {
                val next = upcoming?.takeIf { it.language == null } ?: break
                val passage = next.passage
                val from = passage.startCharacter ?: 0
                val spoken = words(passage.text).filter { it.offset >= from }
                val end = if (passage.endsSection) Rest.HEADING else Rest.PARAGRAPH
                spoken.forEachIndexed { index, word ->
                    yield(word.at(next.start + word.offset, if (index == spoken.lastIndex) end else word.rest))
                }
                upcoming = take()
            }
        }

    private suspend fun awaitRoom() {
        val temperature = heat()
        if (temperature == Heat.HOT) throw SpeechTooHot()
        when {
            temperature == Heat.WARM -> reserve.first { it < WARM }
            reserve.value >= FULL -> reserve.first { it < REFILL }
        }
    }
}
