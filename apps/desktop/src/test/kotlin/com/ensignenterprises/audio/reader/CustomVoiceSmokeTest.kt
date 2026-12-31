package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.reader.kokoro.BOOK_PACE
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.KokoroNarrator
import com.ensignenterprises.audio.reader.kokoro.SpeechPlayback
import com.ensignenterprises.audio.reader.kokoro.paceSpeech
import com.ensignenterprises.audio.reader.kokoro.speechPlan
import com.ensignenterprises.audio.reader.kokoro.speechTokens
import com.ensignenterprises.audio.reader.voices.CustomVoiceStore
import com.ensignenterprises.audio.reader.voices.Microphone
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VOICE_SCRIPT
import com.ensignenterprises.audio.reader.voices.VoiceStudio
import com.ensignenterprises.audio.reader.voices.enrollment
import com.ensignenterprises.audio.reader.voices.resample
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomVoiceSmokeTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** The "speaker" is a bundled voice reading the script, so no one's real voice is needed. */
    @Test
    fun aRecordedScriptBecomesAVoiceTheReaderNarratesWith() = runBlocking {
        val path = System.getProperty("enzign.kokoro.smoke")
        assumeTrue(path != null)
        val assets = DesktopKokoroAssets(Path.of(path))
        KokoroModel(assets).use { model ->
            model.prepare()
            val style = model.voice("af_heart")
            val chunks = speechPlan(model.pronunciation().words(VOICE_SCRIPT).asSequence())
            val spoken = chunks.map { piece ->
                val tokens = speechTokens(piece, model.vocabulary())
                paceSpeech(model.render(tokens.ids, style, BOOK_PACE), piece, tokens, 1f).samples
            }.reduce(FloatArray::plus)
            var heard = 0
            val studio = VoiceStudio(
                model, SpeechPlayback { source, report ->
                    while (!source.ended) {
                        val clip = source.next()
                        if (clip == null) {
                            kotlinx.coroutines.yield()
                        } else {
                            heard += clip.samples.count { it != 0f }
                            clip.words.forEach { report(it) }
                        }
                    }
                },
                CustomVoiceStore(folder.root.toPath()), Microphone { resample(spoken, KOKORO_RATE, VOICE_RATE) },
                assets.enrollment(),
            )
            assertTrue(studio.supported())
            val pack = studio.encode(studio.record { true })
            studio.preview(pack)
            assertTrue(heard > KOKORO_RATE)
            val voice = studio.save("Synthetic", pack)
            val narrator = KokoroNarrator(WaitingNarrator(), studio.model, studio.playback)
            assertTrue(voice.id in narrator.voices())
            heard = 0
            narrator.speak(voice.id, "The small lantern guided the travelers.", 1f) {}
            assertTrue(heard > KOKORO_RATE / 2)
            assertNull(narrator.fallbackNotice)
            assertEquals(listOf(voice), studio.saved())
        }
    }
}
