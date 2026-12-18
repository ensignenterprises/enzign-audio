package com.ensignenterprises.audio.reader.kokoro

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.reader.Narrator
import com.ensignenterprises.audio.reader.speakWithEstimates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

internal fun interface KokoroPlayback {
    suspend fun play(
        audio: KokoroAudio,
        onWord: (Int) -> Unit,
    )
}

internal class KokoroNarrator(
    private val system: Narrator,
    private val model: KokoroSynthesis,
    private val playback: KokoroPlayback,
    private val canSynthesize: () -> Boolean = { true },
) : Narrator {
    private val available by lazy { runCatching(model::voices).getOrDefault(emptyList()) }
    private var disabled = false
    private var slowChunks = 0
    private val american by lazy { model.pronunciation(british = false) }
    private val british by lazy { model.pronunciation(british = true) }
    private val vocabulary by lazy(model::vocabulary)

    override var fallbackNotice: String? by mutableStateOf(null)
        private set

    override fun measuredWords(voice: String): Boolean = KokoroVoice.isBundledLabel(voice)

    override val reportsWords get() = system.reportsWords

    override suspend fun voices(): List<String> = available.map(KokoroVoice::label) + systemVoices()

    override suspend fun speak(
        voice: String,
        text: String,
        speed: Float,
        onWord: (Int) -> Unit,
    ) {
        val natural = available.firstOrNull { it.label == voice }
        if (!measuredWords(voice)) {
            fallbackNotice = null
            system.speak(voice, text, speed, onWord)
            return
        }
        val language = withContext(Dispatchers.Default) { nonEnglishLanguage(text) }
        var resume = 0
        val ready = !disabled && canSynthesize()
        if (language == null && natural != null && ready) {
            try {
                narrate(natural.id, text, speed) { offset ->
                    resume = offset
                    onWord(offset)
                }
                return
            } catch (error: CancellationException) {
                throw error
            } catch (_: UnsupportedPronunciation) {
                // Continue this passage through a local voice.
            } catch (_: Exception) {
                disabled = true
            } catch (_: LinkageError) {
                disabled = true
            }
        }
        val offline =
            try {
                system.fallbackVoice(language)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        if (offline == null) {
            fallbackNotice = "Install an offline system voice to continue narration."
            throw IOException("An offline voice is needed")
        }
        fallbackNotice = "Using an offline system voice."
        system.speakWithEstimates(offline, text.substring(resume), speed) { onWord(resume + it) }
    }

    private suspend fun systemVoices(): List<String> =
        try {
            system.voices()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }

    private suspend fun narrate(
        voice: String,
        text: String,
        speed: Float,
        onWord: (Int) -> Unit,
    ) = coroutineScope {
        val (chunks, style) =
            withContext(Dispatchers.Default) {
                model.prepare()
                val pronunciation = if (voice.startsWith('b')) british else american
                kokoroChunks(pronunciation.words(text), vocabulary) to model.voice(voice)
            }

        fun queue() =
            async(Dispatchers.Default) {
                runCatching {
                    if (chunks.hasNext()) {
                        val input = chunks.next()
                        measureTimedValue { model.render(input, style, speed) }
                    } else {
                        null
                    }
                }
            }
        var pending = queue()
        while (true) {
            val (audio, elapsed) = pending.await().getOrThrow() ?: break
            if (!canSynthesize()) throw UnsupportedPronunciation()
            val seconds = audio.samples.size.toDouble() / KOKORO_RATE
            slowChunks = if (elapsed >= seconds.seconds) slowChunks + 1 else 0
            if (slowChunks >= 2) throw IOException("Synthesis cannot keep up")
            pending = queue()
            playback.play(audio, onWord)
        }
    }

    override fun releaseModel() = model.close()

    override fun close() {
        model.close()
        system.close()
    }
}
