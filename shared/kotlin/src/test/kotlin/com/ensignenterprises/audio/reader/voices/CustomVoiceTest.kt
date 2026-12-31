package com.ensignenterprises.audio.reader.voices

import com.ensignenterprises.audio.reader.Narrator
import com.ensignenterprises.audio.reader.ReaderNarration
import com.ensignenterprises.audio.reader.kokoro.EnglishPronunciation
import com.ensignenterprises.audio.reader.kokoro.EnglishSounds
import com.ensignenterprises.audio.reader.kokoro.KokoroNarrator
import com.ensignenterprises.audio.reader.kokoro.KokoroSynthesis
import com.ensignenterprises.audio.reader.kokoro.KokoroVoice
import com.ensignenterprises.audio.reader.kokoro.RawSpeech
import com.ensignenterprises.audio.reader.kokoro.SoundTable
import com.ensignenterprises.audio.reader.kokoro.SpeechPlayback
import com.ensignenterprises.audio.reader.kokoro.kokoroTables
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomVoiceTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val directory by lazy { folder.root.toPath().resolve("voices") }
    private val store by lazy { CustomVoiceStore(directory) }

    @Test
    fun voicesKeepTheirIdNameAndPackAcrossRelaunchAndNothingElse() {
        val first = store.save("  Nana \n", pack(1f))
        assertThrows(VoiceProblem::class.java) { store.save("nana", pack(2f)) }
        val second = store.save("Reading", pack(2f))
        val reopened = CustomVoiceStore(directory)
        assertEquals("Nana", first.name)
        assertEquals(setOf(first, second), reopened.list().toSet())
        assertEquals(2f, reopened.pack(second.id).asFloatBuffer().get(0))
        assertEquals(2, Files.list(directory).use { it.count() }.toInt())
        reopened.remove(first.id)
        assertEquals(listOf(second), reopened.list())
        assertThrows(IOException::class.java) { reopened.pack(first.id) }
    }

    @Test
    fun damagedPacksAndUnsafeIdsAreRefused() {
        assertThrows(IOException::class.java) { store.save("Short", ByteArray(8)) }
        assertThrows(IOException::class.java) { store.save("NaN", pack(Float.NaN)) }
        assertThrows(VoiceProblem::class.java) { store.save(" \n ", pack(1f)) }
        assertEquals(emptyList<CustomVoice>(), store.list())
        val voice = store.save("Cut off", pack(1f))
        val file = directory.resolve("${voice.id}.voice")
        Files.write(file, Files.readAllBytes(file).copyOf(5_000))
        assertEquals(emptyList<CustomVoice>(), store.list())
        assertThrows(IllegalArgumentException::class.java) { store.remove("custom-../../settings") }
    }

    @Test
    fun narrationUsesTheSavedPackAndDropsItOnceRemoved() = runBlocking {
        val model = FakeModel()
        var played = 0
        val studio = studio(model, playback = { source, _ ->
            while (!source.ended) {
                if (source.next() != null) played++ else yield()
            }
        })
        val narrator = KokoroNarrator(SystemVoice(), studio.model, studio.playback)
        assertEquals(listOf(HEART, "System"), narrator.voices())
        val voice = studio.save("Nana", pack(3f))
        assertEquals(listOf(HEART, voice.id, "System"), narrator.voices())
        narrator.speak(voice.id, "The bell rang.", 1f) {}
        assertEquals(3f, model.style)
        assertEquals(1, played)
        assertNull(narrator.fallbackNotice)
        studio.remove(voice.id)
        assertEquals(listOf(HEART, "System"), narrator.voices())
    }

    @Test
    fun buildsWithoutTheModelOfferNoCustomVoices() = runBlocking {
        store.save("Nana", pack(1f))
        val studio = studio(FakeModel(available = false))
        assertFalse(studio.supported())
        assertEquals(emptyList<KokoroVoice>(), studio.model.voices())
        assertFalse(studio(FakeModel(), encoderPresent = false).supported())
        assertTrue(studio(FakeModel()).supported())
    }

    @Test
    fun aRecordingIsMatchedOncePreviewedSavedAndForgotten() = runBlocking {
        val model = FakeModel()
        var encoded = 0
        val saved = mutableListOf<CustomVoice>()
        val studio = studio(model, microphone = { elapsed ->
            var seconds = 0
            while (elapsed(seconds.toFloat())) seconds++.also { yield() }
            tone(VOICE_RATE, seconds)
        }, encoder = { encoded++; pack(4f) })
        val draft = draft(studio) { saved += it }
        draft.record()
        waitUntil { draft.elapsed >= 7 }
        draft.stop()
        draft.idle()
        assertTrue(checkNotNull(draft.clip).seconds >= 7)
        draft.rename("Nana")
        draft.preview()
        draft.idle()
        assertEquals(4f, model.style)
        assertEquals(emptyList<CustomVoice>(), store.list())
        draft.allowed = true
        draft.save()
        draft.idle()
        assertNull(draft.message)
        assertEquals(1, encoded)
        assertEquals(saved, store.list())
        assertNull(draft.clip)
    }

    @Test
    fun unusableRecordingsExplainThemselvesAndSaveNothing() = runBlocking {
        val studio = studio(FakeModel(), microphone = { tone(VOICE_RATE, 2) }, encoder = {
            throw IllegalArgumentException("Too noisy.")
        })
        val draft = draft(studio)
        draft.record()
        draft.idle()
        assertTrue(draft.message.orEmpty().contains("too short"))
        assertNull(draft.clip)
        draft.import { draft.consume { readWav(wav(tone(VOICE_RATE, 6)).inputStream()) } }
        draft.idle()
        draft.rename("Nana")
        draft.allowed = true
        draft.save()
        draft.idle()
        assertEquals("Too noisy.", draft.message)
        draft.import { throw IOException("a private path") }
        draft.idle()
        assertEquals("Couldn’t read that file.", draft.message)
        assertEquals(6, draft.clip?.seconds)
        assertEquals(emptyList<CustomVoice>(), store.list())
    }

    @Test
    fun leavingTheAppStopsTheMicrophoneAndDropsTheRecording() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val studio = studio(FakeModel(), microphone = {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                released.complete(Unit)
            }
        })
        val draft = draft(studio)
        draft.record()
        withTimeout(5_000) { started.await() }
        draft.interrupt()
        withTimeout(5_000) { released.await() }
        draft.idle()
        assertNull(draft.clip)
        assertTrue(draft.message.orEmpty().contains("interrupted"))
    }

    @Test
    fun everyRecordingNeedsItsOwnPermissionBeforeItIsSaved() = runBlocking {
        val draft = draft(studio(FakeModel()))
        val add = suspend { draft.consume { readWav(wav(tone(VOICE_RATE, 6)).inputStream()) } }
        draft.import(add)
        draft.idle()
        draft.rename("Nana")
        draft.save()
        draft.idle()
        assertEquals("Confirm that you may use this voice.", draft.message)
        assertEquals(emptyList<CustomVoice>(), store.list())
        assertFalse(draft.canSave)
        draft.allowed = true
        assertTrue(draft.canSave)
        draft.import(add)
        draft.idle()
        assertFalse(draft.allowed)
        draft.allowed = true
        draft.save()
        draft.idle()
        assertEquals(listOf("Nana"), store.list().map { it.name })
    }

    @Test
    fun takingBackPermissionWhileMatchingSavesNothing() = runBlocking {
        val matching = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val draft = draft(studio(FakeModel(), encoder = {
            matching.complete(Unit)
            release.await()
            pack(1f)
        }))
        draft.import { draft.consume { readWav(wav(tone(VOICE_RATE, 6)).inputStream()) } }
        draft.idle()
        draft.rename("Nana")
        draft.allowed = true
        draft.save()
        withTimeout(5_000) { matching.await() }
        draft.allowed = false
        release.countDown()
        draft.idle()
        assertEquals("Confirm that you may use this voice.", draft.message)
        assertEquals(emptyList<CustomVoice>(), store.list())
    }

    @Test
    fun cancellingWhileTheVoiceIsWrittenLeavesNoVoice() = runBlocking {
        val saved = mutableListOf<CustomVoice>()
        val draft = draft(studio(FakeModel())) { saved += it }
        draft.import { draft.consume { readWav(wav(tone(VOICE_RATE, 6)).inputStream()) } }
        draft.idle()
        draft.rename("Nana")
        draft.allowed = true
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val disk = thread {
            synchronized(store) {
                held.countDown()
                release.await()
            }
        }
        held.await()
        draft.save()
        waitUntil { draft.task == VoiceTask.SAVING }
        // Let the write start and wait for the store.
        delay(200)
        draft.close()
        release.countDown()
        draft.idle()
        disk.join()
        assertEquals(emptyList<CustomVoice>(), store.list())
        assertEquals(emptyList<CustomVoice>(), saved)
    }

    @Test
    fun leavingTheAppStopsAPreviewBeforeItPlaysButLetsASaveFinish() = runBlocking {
        var played = 0
        var matching = CompletableDeferred<Unit>()
        var release = CountDownLatch(1)
        val studio = studio(FakeModel(), playback = { _, _ -> played++ }, encoder = {
            matching.complete(Unit)
            release.await()
            pack(1f)
        })
        val draft = draft(studio)
        draft.import { draft.consume { readWav(wav(tone(VOICE_RATE, 6)).inputStream()) } }
        draft.idle()
        draft.preview()
        withTimeout(5_000) { matching.await() }
        draft.interrupt()
        release.countDown()
        draft.idle()
        assertEquals(0, played)
        assertEquals(6, draft.clip?.seconds)

        matching = CompletableDeferred()
        release = CountDownLatch(1)
        draft.rename("Nana")
        draft.allowed = true
        draft.save()
        withTimeout(5_000) { matching.await() }
        draft.interrupt()
        release.countDown()
        draft.idle()
        assertEquals(listOf("Nana"), store.list().map { it.name })
    }

    @Test
    fun aClipGivesUpTheSpeakerWhenSomethingElsePlays() = runBlocking {
        val held = mutableListOf<String>()
        val narration = ReaderNarration(this, { SystemVoice() }, holdSpeaker = { block ->
            held += "claim"
            try {
                block()
            } finally {
                held += "release"
            }
        })
        assertTrue(narration.solo { held += "play" })
        assertEquals(listOf("claim", "play", "release"), held)
        val started = CompletableDeferred<Unit>()
        var finished = true
        val clip = launch {
            finished = narration.solo {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(5_000) { started.await() }
        narration.yieldControls()
        withTimeout(5_000) { clip.join() }
        assertFalse(finished)
        assertEquals("release", held.last())
    }

    @Test
    fun aSilentMicrophoneDriverCannotHangAndLongRecordingsStop() = runBlocking {
        val capped = collectSpeech(VOICE_RATE, { true }) { it.size }
        assertEquals(MAX_CLIP_SECONDS * VOICE_RATE, capped.size)
        val stuck = launch { collectSpeech(VOICE_RATE, { true }) { 0 } }
        yield()
        withTimeout(1_000) { stuck.cancelAndJoin() }
        val gaveUp = runCatching { withTimeout(20_000) { collectSpeech(VOICE_RATE, { true }) { 0 } } }
        assertEquals("Microphone stopped", gaveUp.exceptionOrNull()?.message)
    }

    private fun CoroutineScope.draft(studio: VoiceStudio, onSaved: (CustomVoice) -> Unit = {}): VoiceDraft {
        val narration = ReaderNarration(this, { SystemVoice() })
        return VoiceDraft(this, studio, narration::solo, onSaved)
    }

    private suspend fun VoiceDraft.idle() = waitUntil { task == null }

    private suspend fun waitUntil(ready: () -> Boolean) = withTimeout(10_000) { while (!ready()) yield() }

    private fun studio(
        model: KokoroSynthesis,
        playback: SpeechPlayback = SpeechPlayback { _, _ -> },
        microphone: Microphone = Microphone { error("No microphone") },
        encoderPresent: Boolean = true,
        encoder: (FloatArray) -> ByteArray = { pack(1f) },
    ) = VoiceStudio(model, playback, store, microphone, VoiceEnrollment({ encoderPresent }, encode = encoder))

    private fun pack(value: Float): ByteArray =
        ByteBuffer.allocate(VOICE_PACK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .apply { while (hasRemaining()) putFloat(value) }.array()

    private class SystemVoice : Narrator {
        override suspend fun voices() = listOf("System")
        override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) =
            error("Unexpected system speech")
        override fun close() = Unit
    }

    private class FakeModel(private val available: Boolean = true) : KokoroSynthesis {
        var style: Float? = null
        private val g2p = EnglishPronunciation(EnglishSounds(kokoroTables, SoundTable(emptyMap())))

        override fun pronunciation(british: Boolean) = g2p
        override fun vocabulary(): Map<Char, Long> = (' '..'℀').associateWith { it.code.toLong() }
        override fun voices() = if (available) listOf(KokoroVoice("af_heart")) else throw UnsatisfiedLinkError()
        override fun voice(id: String): ByteBuffer = error("Unexpected bundled voice")
        override fun prepare() = Unit
        override fun render(ids: LongArray, voice: ByteBuffer, speed: Float): RawSpeech {
            style = voice.asFloatBuffer().get(0)
            return RawSpeech(FloatArray(ids.size * 600) { 0.2f }, LongArray(ids.size) { 1 })
        }
        override fun close() = Unit
    }

    private companion object {
        val HEART = KokoroVoice("af_heart").label
    }
}
