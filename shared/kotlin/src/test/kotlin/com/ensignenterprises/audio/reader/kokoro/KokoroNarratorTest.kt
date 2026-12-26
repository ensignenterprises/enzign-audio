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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class KokoroNarratorTest {
    @Test
    fun directSystemSpeechPreservesLeadingPunctuation() = runBlocking {
        val system = SystemVoice()
        val narrator = KokoroNarrator(system, SyntheticModel(), silentPlayback)
        val text = "…The bell rang."
        val callbacks = mutableListOf<Int>()
        narrator.speak("System", text, 1f) { callbacks += it }
        assertEquals(listOf(text), system.spoken)
        assertEquals(listOf(0), callbacks)
    }

    @Test
    fun aFailureResumesFromTheLastAudibleWord() = runBlocking {
        val system = SystemVoice()
        val heard = mutableListOf<Int>()
        val narrator = KokoroNarrator(system, SyntheticModel(onRender = { check(it != 2) }), instantPlayback)
        narrator.speak(VOICE, "$FIRST $SECOND", 1f) { heard += it }
        assertEquals(listOf("morning. $SECOND"), system.spoken)
        assertEquals("Using an offline system voice.", narrator.fallbackNotice)
        assertEquals(listOf(0, 4, 9, 14, 17, 21), heard.take(6))
    }

    @Test
    fun theNextPieceIsPreparedDuringPlaybackAndCancelStopsAudio() = runBlocking {
        val system = SystemVoice()
        val second = CompletableDeferred<Unit>()
        val model = SyntheticModel(onRender = { if (it == 2) second.complete(Unit) })
        val stopped = CompletableDeferred<Unit>()
        val narrator = KokoroNarrator(system, model, { _, _ ->
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        })
        val reading = launch { narrator.speak(VOICE, "$FIRST $SECOND", 1f) {} }
        withTimeout(5_000) { second.await() }
        reading.cancelAndJoin()
        assertTrue(stopped.isCompleted)
        assertTrue(system.spoken.isEmpty())
    }

    @Test
    fun speechIsPreparedAcrossChaptersButSleepStopsBeforeTheNextOne() = runBlocking {
        val third = CompletableDeferred<Unit>()
        val model = SyntheticModel(onRender = { if (it == 3) third.complete(Unit) })
        val narrator = KokoroNarrator(SystemVoice(), model, { source, heard ->
            withTimeout(5_000) { third.await() }
            instantPlayback.play(source, heard)
        })
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        val book = book(blocks = listOf(FIRST, "", SECOND))
        reading.setSleepTimer(ReaderSleep.CHAPTER)
        reading.start(book, book.words.position(0, 1), persist = {})
        reading.awaitPause()
        assertEquals(book.words.position(1, 0), reading.position)
        assertEquals(ReaderSleep.OFF, reading.sleep)
    }

    @Test
    fun aVoiceThatCannotKeepUpHandsTheRestOfTheBookOver() = runBlocking {
        val system = SystemVoice()
        val narrator = KokoroNarrator(system, SyntheticModel(), { source, heard ->
            instantPlayback.play(limited(source, 1), heard)
            throw SpeechTooSlow()
        })
        val blocks = listOf(FIRST, SECOND, THIRD).mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index + 1), text) }
        val entered = mutableListOf<Int>()
        narrator.speakBlocks(VOICE, blocks.asSequence(), 1f, { entered += it.position.item; true }) { _, _ -> }
        assertEquals(listOf("morning.", SECOND, THIRD), system.spoken)
        assertEquals(listOf(1, 1, 2, 3), entered)
    }

    @Test
    fun aHotPhoneUsesTheSystemVoiceOnlyForNow() = runBlocking {
        val system = SystemVoice()
        var heat = Heat.HOT
        val model = SyntheticModel()
        val narrator = KokoroNarrator(system, model, instantPlayback) { heat }
        narrator.speak(VOICE, FIRST, 1f) {}
        assertEquals(listOf(FIRST), system.spoken)
        heat = Heat.WARM
        narrator.speak(VOICE, FIRST, 1f) {}
        assertEquals(1, model.renders)
        assertEquals(1, system.spoken.size)
    }

    @Test
    fun theNaturalVoiceContinuesAfterAPassageInAnotherLanguage() = runBlocking {
        val system = SystemVoice()
        val narrator = KokoroNarrator(system, SyntheticModel(), instantPlayback)
        val french = "Nous allons chez vous avec cette lettre."
        val blocks = listOf(FIRST, french, THIRD).mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index + 1), text) }
        val heard = mutableListOf<Pair<Int, Int>>()
        narrator.speakBlocks(VOICE, blocks.asSequence(), 1f, { true }) { block, at -> heard += block.position.item to at }
        assertEquals(listOf(french), system.spoken)
        assertEquals("fr", system.language)
        assertEquals(listOf(1, 2, 3), heard.map { it.first }.distinct())
        assertEquals(listOf(0, 2, 8), heard.filter { it.first == 3 }.map { it.second })
        assertNull(narrator.fallbackNotice)
    }

    @Test
    fun aLanguageWithoutAVoiceStopsOnlyWhenItsLettersAreForeign() = runBlocking {
        val system = SystemVoice(languages = setOf("de"))
        val model = SyntheticModel()
        val narrator = KokoroNarrator(system, model, instantPlayback)
        fun blocks(foreign: String) = listOf(FIRST, foreign, THIRD)
            .mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index + 1), text) }.asSequence()
        val heard = mutableListOf<Int>()
        narrator.speakBlocks(VOICE, blocks("Nous allons chez vous avec cette lettre."), 1f, { true }) { block, _ ->
            heard += block.position.item
        }
        assertEquals(listOf(1, 2, 3), heard.distinct())
        assertTrue(system.spoken.isEmpty())

        heard.clear()
        val stopped = runCatching {
            narrator.speakBlocks(VOICE, blocks("அந்த மணி ஒலித்தது. அவர்கள் எழுந்தார்கள்."), 1f, { true }) { block, _ -> heard += block.position.item }
        }
        assertTrue(stopped.exceptionOrNull() is NoOfflineVoice)
        assertEquals(listOf(1), heard.distinct())
        assertEquals("Install an offline system voice to continue narration.", narrator.fallbackNotice)
        val before = model.renders
        narrator.speak(VOICE, FIRST, 1f) {}
        assertTrue("The natural voice is still there", model.renders > before)
        assertNull(narrator.fallbackNotice)

        heard.clear()
        narrator.speakBlocks(VOICE, blocks("λ → π"), 1f, { true }) { block, _ -> heard += block.position.item }
        assertEquals("A lone sign is passed over", listOf(1, 3), heard.distinct())
    }

    @Test
    fun aForeignBookIsNotReadAheadWhileItsFirstPassagePlays() = runBlocking {
        val speaking = CompletableDeferred<Unit>()
        val system = object : Narrator {
            override suspend fun voices() = listOf("System")
            override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
                speaking.complete(Unit)
                awaitCancellation()
            }
            override fun close() = Unit
        }
        val taken = AtomicInteger()
        val blocks = generateSequence(1) { it + 1 }.map {
            taken.incrementAndGet()
            NarrationBlock(ReaderPosition(item = it), "Она вышла из дома рано утром и долго шла вдоль реки.")
        }
        val reading = launch {
            KokoroNarrator(system, SyntheticModel(), instantPlayback).speakBlocks(VOICE, blocks, 1f, { true }) { _, _ -> }
        }
        withTimeout(5_000) { speaking.await() }
        delay(100)
        assertTrue("$taken", taken.get() < 8)
        withTimeout(2_000) { reading.cancelAndJoin() }
    }

    @Test
    fun aForeignEndOfAPassageIsNotSkippedAfterASeek() = runBlocking {
        val text = "The bell rang over the town and the river, and people came to see it from far away, and then they said: " +
            "Она вышла из дома рано утром и долго шла вдоль реки."
        val word = text.substringBefore("Она").trim().split(' ').size
        val narrator = KokoroNarrator(SystemVoice(languages = emptySet()), SyntheticModel(), instantPlayback)
        val start = NarrationBlock(ReaderPosition(item = 1, offset = word), text)
        val stopped = runCatching { narrator.speakBlocks(VOICE, sequenceOf(start), 1f, { true }) { _, _ -> } }
        assertTrue("${stopped.exceptionOrNull()}", stopped.exceptionOrNull() is NoOfflineVoice)
    }

    @Test
    fun printedLinesAreSpokenTogetherAndKeepTheirPlaces() = runBlocking {
        val model = SyntheticModel()
        val narrator = KokoroNarrator(SystemVoice(), model, instantPlayback)
        val lines = listOf("The bell rang over the town and all of", "the people came out to see it.")
        val blocks = lines.mapIndexed { index, text -> NarrationBlock(ReaderPosition(item = index + 1), text) }
        val heard = mutableListOf<Pair<Int, Int>>()
        narrator.speakBlocks(VOICE, blocks.asSequence(), 1f, { true }) { block, at -> heard += block.position.item to at }
        assertEquals(1, model.renders)
        assertEquals(BOOK_PACE, model.speed)
        assertEquals(blocks.flatMap { block -> block.words.map { block.position.item to it.first } }, heard)
    }

    @Test
    fun voiceEnumerationKeepsNativeLoadProbesOffTheCaller() = runBlocking {
        val caller = Thread.currentThread()
        var probeThread: Thread? = null
        val model = SyntheticModel(listVoices = {
            probeThread = Thread.currentThread()
            throw UnsatisfiedLinkError()
        })
        val narrator = KokoroNarrator(SystemVoice(), model, silentPlayback)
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
        val narrator = KokoroNarrator(SystemVoice(), model, instantPlayback)
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        suspend fun read(id: Long) {
            val book = book(id, listOf(FIRST), lastChapter = false)
            reading.start(book, book.words.position(0, 1), persist = {})
            reading.awaitPause()
        }
        read(1)
        assertEquals(1, closed.get())
        read(1)
        assertEquals(1, model.renders)

        reading.voice = VOICE
        read(1)
        assertEquals(2, model.renders)
        assertNull(narrator.fallbackNotice)

        read(1)
        assertEquals(2, closed.get())
        read(2)
        assertEquals(4, model.renders)
        assertNull(narrator.fallbackNotice)
    }

    @Test
    fun missingModelStaysDisabledAfterReset() = runBlocking {
        val model = SyntheticModel(onPrepare = { throw InvalidKokoroModel(FileNotFoundException()) })
        val narrator = KokoroNarrator(SystemVoice(), model, instantPlayback)
        narrator.speak(VOICE, FIRST, 1f) {}
        narrator.resetFailures()
        narrator.speak(VOICE, FIRST, 1f) {}
        assertEquals(1, model.prepares)
    }

    @Test
    fun disposeReturnsBeforeInferenceAndClosesOffTheCallerAfterItJoins() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val closed = CompletableDeferred<Thread>()
        val model = SyntheticModel(
            onRender = {
                started.complete(Unit)
                check(resume.await(5, TimeUnit.SECONDS))
            },
            onClose = { closed.complete(Thread.currentThread()) },
        )
        val narrator = KokoroNarrator(SystemVoice(), model, instantPlayback)
        val reading = ReaderNarration(this, { narrator }, savedVoice = VOICE)
        val book = book()
        val caller = Thread.currentThread()
        reading.start(book, book.words.position(0, 1), persist = {})
        try {
            withTimeout(5_000) { started.await() }
            reading.close()
            assertFalse(closed.isCompleted)
        } finally {
            resume.countDown()
        }
        assertTrue(withTimeout(5_000) { closed.await() } != caller)
    }

    @Test
    fun stoppingEndsASynthesisThatNobodyWillHear() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val interrupted = CountDownLatch(1)
        val model = SyntheticModel(
            onRender = {
                started.complete(Unit)
                check(interrupted.await(5, TimeUnit.SECONDS))
                error("Interrupted")
            },
            onInterrupt = interrupted::countDown,
        )
        val system = SystemVoice()
        val reading = launch { KokoroNarrator(system, model, instantPlayback).speak(VOICE, FIRST, 1f) {} }
        withTimeout(5_000) { started.await() }
        withTimeout(2_000) { reading.cancelAndJoin() }
        assertTrue(system.spoken.isEmpty())
    }

    @Test
    fun readingFromInsideANumberKeepsItsPlace() = runBlocking {
        val text = "Paid \$12.50 and measured 3.14."
        for ((word, places) in listOf(2 to listOf(9, 12, 16, 25, 27), 6 to listOf(27))) {
            val heard = mutableListOf<Int>()
            val narrator = KokoroNarrator(SystemVoice(), SyntheticModel(), instantPlayback)
            narrator.speakBlocks(
                VOICE, sequenceOf(NarrationBlock(ReaderPosition(item = 1, offset = word), text)), 1f, { true },
            ) { _, offset -> heard += offset }
            assertEquals(places, heard)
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

    private class SystemVoice(private val languages: Set<String>? = null) : Narrator {
        val spoken = mutableListOf<String>()
        var language: String? = null
        override suspend fun voices() = listOf("System")
        override suspend fun fallbackVoice(language: String?): String? {
            if (language != null) this.language = language
            return "System".takeIf { language == null || languages == null || language in languages }
        }
        override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
            spoken += text
            onWord(0)
        }
        override fun close() = Unit
    }

    /** A model that hums one frame for each token. */
    private class SyntheticModel(
        private val listVoices: () -> List<KokoroVoice> = { listOf(KokoroVoice("af_heart")) },
        private val onPrepare: () -> Unit = {},
        private val onRender: (Int) -> Unit = {},
        private val onClose: () -> Unit = {},
        private val onInterrupt: () -> Unit = {},
    ) : KokoroSynthesis {
        private val pronunciation = EnglishPronunciation(EnglishSounds(kokoroTables, SoundTable(emptyMap())))
        var renders = 0
            private set
        var prepares = 0
            private set
        var speed = 0f
            private set

        override fun pronunciation(british: Boolean) = pronunciation
        override fun vocabulary(): Map<Char, Long> = ('\u0020'..'\u2100').associateWith { it.code.toLong() }
        override fun voices() = listVoices()
        override fun voice(id: String): ByteBuffer = ByteBuffer.allocate(0)
        override fun prepare() {
            prepares++
            onPrepare()
        }
        override fun render(ids: LongArray, voice: ByteBuffer, speed: Float): RawSpeech {
            this.speed = speed
            onRender(++renders)
            return RawSpeech(FloatArray(ids.size * 600) { 0.2f }, LongArray(ids.size) { 1 })
        }
        override fun interrupt() = onInterrupt()
        override fun close() = onClose()
    }

    private companion object {
        const val FIRST = "The bell rang in the morning."
        val SECOND = "Soon there was just rain, " + "and it fell on the town and the river ".repeat(3) + "until dark."
        const val THIRD = "A quiet house."
        val VOICE = KokoroVoice("af_heart").label
        val silentPlayback = SpeechPlayback { _, _ -> error("Unexpected audio") }

        /** Hears every word as soon as it is ready. */
        val instantPlayback = SpeechPlayback { source, heard ->
            var stopped = false
            while (!stopped) {
                val speech = source.next()
                if (speech == null && source.ended) break
                stopped = speech?.words?.any { !heard(it) } == true
                yield()
            }
        }

        fun limited(source: SpeechSource, pieces: Int) = object : SpeechSource {
            private var taken = 0
            override val ended get() = taken == pieces
            override fun next() = if (ended) null else source.next()?.also { taken++ }
        }
    }
}
