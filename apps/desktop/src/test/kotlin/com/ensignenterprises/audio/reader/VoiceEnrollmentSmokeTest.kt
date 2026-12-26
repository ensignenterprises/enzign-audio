package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.reader.kokoro.BOOK_PACE
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.VoiceEncoder
import com.ensignenterprises.audio.reader.kokoro.paceSpeech
import com.ensignenterprises.audio.reader.kokoro.speechPlan
import com.ensignenterprises.audio.reader.kokoro.speechTokens
import com.ensignenterprises.audio.reader.voices.CustomVoiceStore
import com.ensignenterprises.audio.reader.voices.VOICE_PREVIEW
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VOICE_SCRIPT
import com.ensignenterprises.audio.reader.voices.resample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.file.Path

/** Uses only speech synthesized by the bundled model. No microphone or personal clips. */
class VoiceEnrollmentSmokeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun registerTwoSpeakersAndReadNewTextFromTheirSavedPacks() {
        val root = System.getProperty("enzign.kokoro.smoke")
        assumeTrue(root != null)
        val assets = DesktopKokoroAssets(Path.of(root))
        val folder = temp.newFolder().toPath()
        val store = CustomVoiceStore(folder)
        KokoroModel(assets).use { model ->
            model.prepare()
            fun say(text: String, pack: ByteBuffer): FloatArray {
                val plan = speechPlan(model.pronunciation().words(text).asSequence())
                return plan.map { piece ->
                    val tokens = speechTokens(piece, model.vocabulary())
                    val speech = model.render(tokens.ids, pack, BOOK_PACE)
                    val audio = paceSpeech(speech, piece, tokens, 1f)
                    assertTrue(audio.words.isNotEmpty())
                    assertTrue(audio.words.zipWithNext().all { it.second.sample >= it.first.sample })
                    audio.samples
                }.reduce { a, b -> a + b }
            }
            val custom = listOf("af_heart", "am_michael").map { id ->
                val recording = resample(say(VOICE_SCRIPT, model.voice(id)), KOKORO_RATE, VOICE_RATE)
                val rows = VoiceEncoder.encode(recording, assets)
                val voice = store.save(id, rows)
                val loaded = CustomVoiceStore(folder).pack(voice.id)
                assertFalse(loaded == model.voice(id))
                assertTrue(say(VOICE_PREVIEW, loaded).any { it > 0.01f })
                loaded
            }
            assertFalse(custom.first() == custom.last())
            assertEquals(2, store.list().size)
        }
    }
}
