@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.NarrationBlock
import com.ensignenterprises.audio.reader.Narrator
import com.ensignenterprises.audio.reader.ReaderBook
import com.ensignenterprises.audio.reader.ReaderChapter
import com.ensignenterprises.audio.reader.ReaderDocument
import com.ensignenterprises.audio.reader.ReaderNarration
import com.ensignenterprises.audio.reader.ReaderPosition
import com.ensignenterprises.audio.reader.ReaderSleep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class KokoroNarratorTest {
    @Test
    fun directSystemSpeechPreservesLeadingPunctuation() = runBlocking {
        val system = SystemVoice()
        val narrator = KokoroNarrator(system, SyntheticModel(), KokoroPlayback { _, _ -> error("Unexpected audio") })
        val text = "…The bell rang."
        val callbacks = mutableListOf<Int>()
        narrator.speak("System", text, 1f) { callbacks += it }
        assertEquals(text, system.spoken)
        assertEquals(listOf(0), callbacks)
    }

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

    @Test
    fun prefetchCrossesParagraphAndChapterButSleepStopsBeforeChapterAudio() = runBlocking {
        val rendered = List(3) { CompletableDeferred<Unit>() }
        val model = SyntheticModel(onRender = { rendered[it - 1].complete(Unit) })
        var played = 0
        val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { _, _ ->
            withTimeout(5_000) { rendered[++played].await() }
        })
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        val book = book(blocks = listOf(FIRST, "", SECOND))
        reading.setSleepTimer(ReaderSleep.CHAPTER)
        reading.start(book, book.words.position(0, 1), persist = {})
        reading.awaitPause()
        assertEquals(2, played)
        assertEquals(book.words.position(1, 0), reading.position)
        assertEquals(ReaderSleep.OFF, reading.sleep)
    }

    @Test
    fun repeatedEmptyQueueFallsBackAtTheNextParagraph() = runBlocking {
        val second = RenderGate()
        val third = RenderGate()
        val model = SyntheticModel(onRender = { if (it == 2) second.hold() else if (it == 3) third.hold() })
        val system = SystemVoice()
        val enteredSecond = CompletableDeferred<Unit>()
        val enteredThird = CompletableDeferred<Unit>()
        var played = 0
        val narrator = KokoroNarrator(system, model, KokoroPlayback { _, _ ->
            withTimeout(5_000) { if (++played == 1) second.started.await() else third.started.await() }
        })
        val phrases = listOf(FIRST, SECOND, THIRD)
        val blocks = phrases.mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index), text) }
        val reading = launch {
            narrator.speakBlocks(VOICE, blocks.asSequence(), 1f, enter = {
                if (it.position.item == 1) enteredSecond.complete(Unit)
                if (it.position.item == 2) enteredThird.complete(Unit)
                true
            }) { _, _ -> }
        }
        try {
            withTimeout(5_000) {
                enteredSecond.await()
                second.resume()
                enteredThird.await()
                third.resume()
                reading.join()
            }
            assertEquals(2, played)
            assertEquals(THIRD, system.spoken)
        } finally {
            second.resume()
            third.resume()
            reading.cancelAndJoin()
        }
    }

    @Test
    fun audioDeviceWorkStaysOnTheAudioDispatcherAndWordsReturnToTheCaller() = runBlocking {
        val caller = Thread.currentThread()
        val operations = mutableListOf<String>()
        lateinit var worker: Thread
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "test-kokoro-audio").also { worker = it }
        }.asCoroutineDispatcher().use { audio ->
            val player = kokoroAudioPlayback(audio) { _, word ->
                assertEquals(worker, Thread.currentThread())
                operations += "open"
                try {
                    operations += "write"
                    word(7)
                } finally {
                    assertEquals(worker, Thread.currentThread())
                    operations += "close"
                }
            }
            player.play(KokoroAudio(floatArrayOf(0f), emptyList())) {
                assertEquals(caller, Thread.currentThread())
                operations += "word $it"
            }
        }
        assertEquals(listOf("open", "write", "word 7", "close"), operations)
    }

    @Test
    fun voiceEnumerationKeepsNativeLoadProbesOffTheCaller() = runBlocking {
        val caller = Thread.currentThread()
        var probeThread: Thread? = null
        val model = SyntheticModel(listVoices = {
            probeThread = Thread.currentThread()
            throw UnsatisfiedLinkError()
        })
        val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { _, _ -> error("Unexpected audio") })
        assertEquals(listOf("System"), narrator.voices())
        assertTrue(probeThread != null && probeThread != caller)
    }

    @Test
    fun transientFailureReleasesModelAndRetriesOnVoiceSelectionAndNewBook() = runBlocking {
        val caller = Thread.currentThread()
        val closed = AtomicInteger()
        val model = SyntheticModel(
            onRender = { check(it != 1 && it != 3) },
            onClose = { check(Thread.currentThread() != caller); closed.incrementAndGet() },
        )
        var played = 0
        val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { _, _ -> played++ })
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        fun start(id: Long) {
            val book = book(id, listOf(FIRST), lastChapter = false)
            reading.start(book, book.words.position(0, 1), persist = {})
        }
        start(1)
        reading.awaitPause()
        assertEquals(1, closed.get())
        assertEquals(0, played)

        start(1)
        reading.awaitPause()
        assertEquals(1, model.renders)

        reading.voice = VOICE
        start(1)
        reading.awaitPause()
        assertEquals(1, played)

        start(1)
        reading.awaitPause()
        assertEquals(2, closed.get())
        start(2)
        reading.awaitPause()
        assertEquals(2, played)
        assertNull(narrator.fallbackNotice)
    }

    @Test
    fun missingModelStaysDisabledAfterReset() = runBlocking {
        val model = SyntheticModel(onPrepare = { throw InvalidKokoroModel(FileNotFoundException()) })
        val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { _, _ -> error("Unexpected audio") })
        narrator.speak(VOICE, FIRST, 1f) {}
        narrator.resetFailures()
        narrator.speak(VOICE, FIRST, 1f) {}
        assertEquals(1, model.prepares)
    }

    @Test
    fun disposeReturnsBeforeInferenceAndClosesOffTheCallerAfterItJoins() = runBlocking {
        val gate = RenderGate()
        val closed = CompletableDeferred<Thread>()
        val model = SyntheticModel(onRender = { gate.hold() }, onClose = { closed.complete(Thread.currentThread()) })
        val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { _, _ -> error("Unexpected audio") })
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        val book = book()
        val caller = Thread.currentThread()
        reading.start(book, book.words.position(0, 1), persist = {})
        try {
            withTimeout(5_000) { gate.started.await() }
            reading.close()
            assertFalse(closed.isCompleted)
        } finally {
            gate.resume()
        }
        assertTrue(withTimeout(5_000) { closed.await() } != caller)
    }

    @Test
    fun resumeInsideNumberKeepsPronunciationAndAbsoluteWordTimings() = runBlocking {
        val text = "Paid \$12.50 and measured 3.14."
        val g2p = EnglishPronunciation(emptyMap())
        val allWords = g2p.words(text).toList()
        for (startWord in listOf(2, 6)) {
            val start = allWords[startWord].offset
            val model = SyntheticModel(vocabularyText = text)
            val heard = mutableListOf<Int>()
            val narrator = KokoroNarrator(SystemVoice(), model, KokoroPlayback { audio, word ->
                audio.words.forEach { word(it.offset) }
            })
            narrator.speakBlocks(
                VOICE, sequenceOf(NarrationBlock(ReaderPosition(offset = startWord), text)), 1f, { true },
            ) { _, offset -> heard += offset }
            val expected = kokoroChunks(allWords.drop(startWord).asSequence(), model.vocabulary()).next()
            assertTrue(expected.ids.contentEquals(model.inputs.first().ids))
            assertEquals(start, heard.first())
            assertEquals(allWords.drop(startWord).map { it.offset }, heard)
        }
    }

    private suspend fun ReaderNarration.awaitPause() = withTimeout(5_000) {
        while (playing) yield()
    }

    private fun book(id: Long = 1L, blocks: List<String> = listOf(FIRST, SECOND), lastChapter: Boolean = true): ReaderDocument {
        val chapters = listOf(ReaderChapter("Chapter", blocks))
        return ReaderDocument(
            ReaderBook(id, "Test book", ReaderPosition(), 0),
            if (lastChapter) chapters + ReaderChapter(THIRD, emptyList()) else chapters,
        )
    }

    private class RenderGate {
        val started = CompletableDeferred<Unit>()
        private val resume = CountDownLatch(1)

        fun hold() {
            started.complete(Unit)
            check(resume.await(5, TimeUnit.SECONDS))
        }

        fun resume() = resume.countDown()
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

    private class SyntheticModel(
        private val failSecond: Boolean = false,
        private val vocabularyText: String = "$PASSAGE $THIRD",
        private val listVoices: () -> List<KokoroVoice> = { listOf(KokoroVoice("af_heart")) },
        private val onPrepare: () -> Unit = {},
        private val onRender: (Int) -> Unit = {},
        private val onClose: () -> Unit = {},
    ) : KokoroSynthesis {
        private val g2p = EnglishPronunciation(emptyMap())
        var renders = 0
            private set
        var prepares = 0
            private set
        val second = CompletableDeferred<Unit>()
        val inputs = mutableListOf<KokoroInput>()

        override fun pronunciation(british: Boolean) = g2p
        override fun vocabulary(): Map<Char, Long> = g2p.words(vocabularyText).flatMap { (it.phones + it.after).asSequence() }
            .plus(' ').distinct().mapIndexed { index, symbol -> symbol to (index + 1L) }.toMap()
        override fun voices() = listVoices()
        override fun voice(id: String): ByteBuffer = ByteBuffer.allocate(0)
        override fun prepare() {
            prepares++
            onPrepare()
        }
        override fun render(input: KokoroInput, voice: ByteBuffer, speed: Float): KokoroAudio {
            if (++renders == 2) {
                second.complete(Unit)
                check(!failSecond)
            }
            inputs += input
            onRender(renders)
            return KokoroAudio(FloatArray(KOKORO_RATE), input.offsets.filter { it >= 0 }.distinct().map { KokoroBoundary(0, it) })
        }
        override fun close() = onClose()
    }

    private companion object {
        const val FIRST = "The bell rang in the morning."
        const val SECOND = "Soon there was just rain."
        const val THIRD = "A quiet house."
        const val PASSAGE = "$FIRST $SECOND"
        val VOICE = KokoroVoice("af_heart").label
    }
}
