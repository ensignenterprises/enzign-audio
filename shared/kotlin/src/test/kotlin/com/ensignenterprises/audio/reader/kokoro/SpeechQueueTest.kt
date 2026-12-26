package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.NarrationBlock
import com.ensignenterprises.audio.reader.ReaderPosition
import com.ensignenterprises.audio.reader.narrationPassages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechQueueTest {
    @Test
    fun onlyASlowDeviceGetsAheadFirst() {
        assertTrue(canStart(ready = 2.0, took = 0.6))
        assertFalse(canStart(ready = 2.0, took = 1.4))
        assertTrue(canStart(ready = 6.0, took = 9.0))
        assertFalse(canStart(ready = 0.0, took = 0.0))
    }

    @Test
    fun aSlowDeviceStartsOnceItIsAhead() = runBlocking {
        val pieces = Channel<Unit>(Channel.UNLIMITED)
        val third = CompletableDeferred<Unit>()
        val queue = queue(this, List(6) { ENGLISH }, pieces) { if (it == 3) third.complete(Unit) }
        repeat(2) { pieces.send(Unit) }
        withTimeout(5_000) { third.await() }
        assertNull(queue.next())
        assertFalse(queue.ended)
        pieces.send(Unit)
        assertNotNull(queue.await())
        queue.stop()
    }

    @Test
    fun aShortTextHasNothingToGetAheadOf() = runBlocking {
        val pieces = Channel<Unit>(Channel.UNLIMITED).also { it.send(Unit) }
        val queue = queue(this, listOf(ENGLISH), pieces)
        assertNotNull(queue.await())
        assertNull(queue.next())
        assertTrue(queue.ended)
    }

    @Test
    fun aSlowDeviceStillReachesAPassageForAnotherVoice() = runBlocking {
        val pieces = Channel<Unit>(Channel.UNLIMITED).also { it.send(Unit) }
        val queue = queue(this, listOf(ENGLISH, "Она вышла из дома рано утром и долго шла вдоль реки."), pieces)
        assertNotNull(queue.await())
        withTimeout(5_000) { while (!queue.ended) { queue.next(); delay(5) } }
        assertEquals("ru", queue.foreign?.language)
        queue.stop()
    }

    private suspend fun SpeechQueue.await() = withTimeout(5_000) {
        var speech = next()
        while (speech == null) { delay(5); speech = next() }
        speech
    }

    /** Each piece is 2 s of speech that took 1.4 s to make, and arrives with the next of [pieces]. */
    private fun queue(
        scope: CoroutineScope,
        texts: List<String>,
        pieces: Channel<Unit>,
        onRender: (Int) -> Unit = {},
    ): SpeechQueue {
        var renders = 0
        val blocks = texts.mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index + 1), text) }
        val script = SpeechScript(narrationPassages(blocks.asSequence()).iterator(), { true }, { _, _ -> })
        val pronunciation = EnglishPronunciation(EnglishSounds(kokoroTables, SoundTable(emptyMap())))
        return SpeechQueue(scope, script, { Heat.COOL }, { true }, pronunciation::words) {
            onRender(++renders)
            pieces.receive()
            PacedSpeech(FloatArray(2 * KOKORO_RATE), emptyList(), took = 1.4)
        }
    }

    private companion object {
        const val ENGLISH = "The bell rang over the town and the river."
    }
}
