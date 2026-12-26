package com.ensignenterprises.audio.reader

import android.os.Build
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.reader.kokoro.BOOK_PACE
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.VoiceEncoder
import com.ensignenterprises.audio.reader.kokoro.WordStart
import com.ensignenterprises.audio.reader.kokoro.paceSpeech
import com.ensignenterprises.audio.reader.kokoro.speechPlan
import com.ensignenterprises.audio.reader.kokoro.speechTokens
import com.ensignenterprises.audio.reader.voices.VOICE_PREVIEW
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VOICE_SCRIPT
import com.ensignenterprises.audio.reader.voices.resample
import com.ensignenterprises.audio.reader.voices.voicePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class KokoroRuntimeTest {
    @Test
    fun enrollmentRunsOnThePhoneAndReadsNewWords() {
        assumeTrue(Process.is64Bit() && Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" })
        val assets = AndroidKokoroAssets(InstrumentationRegistry.getInstrumentation().targetContext.assets)
        KokoroModel(assets).use { model ->
            model.prepare()
            val style = model.voice("am_michael")
            val speaker = model.pronunciation()
            val chunks = speechPlan(speaker.words(VOICE_SCRIPT).asSequence())
            val speech =
                chunks
                    .map { piece ->
                        val tokens = speechTokens(piece, model.vocabulary())
                        paceSpeech(model.render(tokens.ids, style, BOOK_PACE), piece, tokens, 1f).samples
                    }.reduce(FloatArray::plus)
            val rows = VoiceEncoder.encode(resample(speech, KOKORO_RATE, VOICE_RATE), assets)
            val phrase = speechPlan(speaker.words(VOICE_PREVIEW).asSequence()).single()
            val tokens = speechTokens(phrase, model.vocabulary())
            val audio = paceSpeech(model.render(tokens.ids, voicePack(rows), BOOK_PACE), phrase, tokens, 1f)
            assertTrue(audio.samples.any { it > 0 })
            assertEquals(readerWords(VOICE_PREVIEW).map { it.first }, audio.words.map(WordStart::offset))
        }
    }

    @Test
    fun packagedRuntimeDiscoversRecommendedVoicesAndRendersTimedAudio() {
        assumeTrue(Process.is64Bit() && Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" })
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        KokoroModel(AndroidKokoroAssets(assets)).use { model ->
            val voices = model.voices().map { it.label }
            assertTrue("Bundled voices unavailable on a supported ABI", voices.containsAll(recommendedVoices))
            model.prepare()
            val text = "A blue kite."
            val piece = speechPlan(model.pronunciation().words(text).asSequence()).single()
            val tokens = speechTokens(piece, model.vocabulary())
            val audio = paceSpeech(model.render(tokens.ids, model.voice("af_heart"), 1f), piece, tokens, 1f)
            assertTrue(audio.samples.any { it > 0 })
            assertEquals(readerWords(text).map { it.first }, audio.words.map(WordStart::offset))
        }
    }
}
