package com.ensignenterprises.audio.reader

import android.os.Build
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.kokoroChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class KokoroRuntimeTest {
    @Test
    fun packagedRuntimeDiscoversRecommendedVoicesAndRendersTimedAudio() {
        assumeTrue(Process.is64Bit() && Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" })
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        KokoroModel(AndroidKokoroAssets(assets)).use { model ->
            val voices = model.voices().map { it.label }
            assertTrue("Bundled voices unavailable on a supported ABI", voices.containsAll(recommendedVoices))
            model.prepare()
            val text = "A blue kite."
            val input = kokoroChunks(model.pronunciation().words(text), model.vocabulary()).asSequence().single()
            val audio = model.render(input, model.voice("af_heart"), 1f)
            assertTrue(audio.samples.any { it > 0 })
            assertEquals(readerWords(text).map { it.first }, audio.words.map { it.offset })
        }
    }
}
