@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.Narrator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class KokoroNarratorTest {
    @Test
    fun failedPrefetchResumesFromTheLastAudibleWord() = runBlocking {
        val system = SystemVoice()
        val model = SyntheticModel(failSecond = true)
        val player = KokoroPlayback { audio, emit -> audio.words.forEach { emit(it.offset) } }
        val narrator = KokoroNarrator(system, model, player)
        narrator.speak(model.voices().single().label, PASSAGE, 1f) {}
        assertEquals("morning. Soon there was just rain.", system.spoken)
        assertEquals("Using an offline system voice.", narrator.fallbackNotice)
    }

    @Test
    fun nextChunkSynthesizesDuringPlaybackAndCancelStopsAudio() = runBlocking {
        val system = SystemVoice()
        val model = SyntheticModel()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val narrator = KokoroNarrator(system, model, KokoroPlayback { _, _ ->
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        })
        val reading = launch { narrator.speak(model.voices().single().label, PASSAGE, 1f) {} }
        try {
            withTimeout(5_000) {
                started.await()
                model.second.await()
            }
        } finally {
            reading.cancelAndJoin()
        }
        assertTrue(stopped.isCompleted)
        assertEquals(null, system.spoken)
    }

    private class SystemVoice : Narrator {
        var spoken: String? = null
        override suspend fun voices() = listOf("System")
        override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
            spoken = text
            onWord(0)
        }
        override fun close() = Unit
    }

    private class SyntheticModel(private val failSecond: Boolean = false) : KokoroSynthesis {
        private val g2p = EnglishPronunciation(emptyMap())
        private var renders = 0
        val second = CompletableDeferred<Unit>()

        override fun pronunciation(british: Boolean) = g2p
        override fun vocabulary(): Map<Char, Long> = g2p.words(PASSAGE).flatMap { (it.phones + it.after).asSequence() }
            .plus(' ').distinct().mapIndexed { index, symbol -> symbol to (index + 1L) }.toMap()
        override fun voices() = listOf(KokoroVoice("af_heart"))
        override fun voice(id: String): ByteBuffer = ByteBuffer.allocate(0)
        override fun prepare() = Unit
        override fun render(input: KokoroInput, voice: ByteBuffer, speed: Float): KokoroAudio {
            if (++renders == 2) {
                second.complete(Unit)
                check(!failSecond)
            }
            return KokoroAudio(FloatArray(KOKORO_RATE), input.offsets.filter { it >= 0 }.distinct().map { KokoroBoundary(0, it) })
        }
        override fun close() = Unit
    }

    private companion object {
        const val PASSAGE = "The bell rang in the morning. Soon there was just rain."
    }
}
