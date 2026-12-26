@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class SpeechPlaybackTest {
    @Test
    fun piecesFlowThroughOneOutputWithoutAGap() = runBlocking {
        val output = FakeOutput()
        var opened = 0
        val words = mutableListOf<Int>()
        val pieces = listOf(piece(20_000, 1), piece(9_000, 2), piece(4_000, 3))
        streamingPlayback { output.also { opened++ } }.play(source(pieces)) { words.add(it.offset) }
        assertEquals(1, opened)
        assertEquals(listOf(1, 2, 3), words)
        assertEquals(listOf(1f, 2f, 3f), output.values.filter { it > 0f }.distinct())
        assertTrue(output.values.take(33_000).none { it == 0f })
        assertTrue(output.closed)
    }

    @Test
    fun silenceCoversAShortWaitAndMarksStayInStep() = runBlocking {
        val output = FakeOutput()
        val heardAt = mutableListOf<Long>()
        val pieces = listOf(piece(48_000, 1), null, null, null, piece(48_000, 2))
        streamingPlayback { output }.play(source(pieces)) { heardAt.add(output.position) }
        val second = output.values.indexOf(2f)
        assertTrue(second > 48_000)
        assertTrue(heardAt[1] >= second)
    }

    @Test
    fun aVoiceThatKeepsStoppingIsTooSlow() {
        val pieces = List(400) { if (it % 8 == 0) piece(2_400, 1) else null }
        assertThrows(SpeechTooSlow::class.java) {
            runBlocking { streamingPlayback { FakeOutput() }.play(source(pieces)) { true } }
        }
    }

    @Test
    fun aStuckDeviceIsReported() {
        val output = FakeOutput(step = 0)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { streamingPlayback { output }.play(source(listOf(piece(48_000, 1)))) { true } }
        }
        assertTrue(output.closed)
    }

    @Test
    fun theListenerCanStopAtAWord() = runBlocking {
        val output = FakeOutput()
        streamingPlayback { output }.play(source(List(3) { piece(24_000, it + 1) })) { it.offset < 2 }
        assertTrue(output.closed)
        assertTrue(output.position < 72_000)
    }

    @Test
    fun deviceWorkStaysOnItsThreadAndWordsReturnToTheCaller() = runBlocking {
        val caller = Thread.currentThread()
        val output = FakeOutput()
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { audio ->
            streamingPlayback(audio) { output }.play(source(listOf(piece(2_400, 1)))) {
                assertEquals(caller, Thread.currentThread())
                true
            }
        }
        assertEquals(1, output.threads.size)
        assertNotEquals(caller, output.threads.single())
    }

    /** A piece whose samples all have the value of its only word. */
    private fun piece(length: Int, word: Int) = PacedSpeech(FloatArray(length) { word.toFloat() }, listOf(WordStart(0, word)))

    /** Each null is a moment when nothing is ready. */
    private fun source(pieces: List<PacedSpeech?>) = object : SpeechSource {
        private val left = ArrayDeque(pieces)
        override val ended get() = left.isEmpty()
        override fun next() = left.removeFirstOrNull()
    }

    private class FakeOutput(private val step: Int = 2_400) : SpeechOutput {
        val values = mutableListOf<Float>()
        val threads = mutableSetOf<Thread>()
        var position = 0L
            private set
        var closed = false
            private set

        override fun write(samples: FloatArray, from: Int): Int {
            threads += Thread.currentThread()
            val count = minOf(samples.size - from, 12_000 - (values.size - position).toInt()).coerceAtLeast(0)
            for (index in from until from + count) values += samples[index]
            return count
        }

        override fun heard(): Long {
            position = minOf(position + step, values.size.toLong())
            return position
        }

        override fun close() {
            threads += Thread.currentThread()
            closed = true
        }
    }
}
