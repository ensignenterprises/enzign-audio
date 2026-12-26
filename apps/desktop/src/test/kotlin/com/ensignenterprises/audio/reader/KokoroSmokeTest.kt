package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.WordStart
import com.ensignenterprises.audio.reader.kokoro.paceSpeech
import com.ensignenterprises.audio.reader.kokoro.speechPlan
import com.ensignenterprises.audio.reader.kokoro.speechTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Path
import java.util.Locale
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

class KokoroSmokeTest {
    @Test
    fun synthesizeOneSentenceWithBothAccents() {
        val path = System.getProperty("enzign.kokoro.smoke")
        assumeTrue(path != null)
        val text = "The small lantern guided the travelers through the quiet forest."
        KokoroModel(DesktopKokoroAssets(Path.of(path))).use { model ->
            val voiceNames = model.voices()
            assertEquals(28, voiceNames.size)
            assertEquals(8, voiceNames.count { it.region == "UK" })
            val load = measureTime { model.prepare() }
            println("ORT session load: $load")
            val americanCar = model.pronunciation(british = false).words("car").single().phones
            val britishCar = model.pronunciation(british = true).words("car").single().phones
            assertEquals("kˈɑɹ", americanCar)
            assertEquals("kˈɑː", britishCar)
            for (name in listOf("af_heart", "bf_emma")) {
                val pronunciation = model.pronunciation(british = name.startsWith('b'))
                val piece = speechPlan(pronunciation.words(text).asSequence()).single()
                val tokens = speechTokens(piece, model.vocabulary())
                val style = model.voice(name)
                val (raw, compute) = measureTimedValue { model.render(tokens.ids, style, 1f) }
                val audio = paceSpeech(raw, piece, tokens, 1f)
                val seconds = audio.samples.size.toDouble() / KOKORO_RATE
                assertEquals(readerWords(text).map { it.first }, audio.words.map(WordStart::offset))
                assertTrue(audio.samples.any { it > 0 })
                val computeSeconds = compute.inWholeMicroseconds / 1_000_000.0
                println(String.format(Locale.ROOT, "%s: %.3fs compute / %.3fs audio, RTF %.3f", name, computeSeconds, seconds, computeSeconds / seconds))
            }
        }
    }
}
