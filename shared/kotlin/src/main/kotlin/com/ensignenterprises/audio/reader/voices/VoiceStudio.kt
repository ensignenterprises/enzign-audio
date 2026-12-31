@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import androidx.compose.runtime.Composable
import com.ensignenterprises.audio.reader.kokoro.BOOK_PACE
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroAssets
import com.ensignenterprises.audio.reader.kokoro.KokoroSynthesis
import com.ensignenterprises.audio.reader.kokoro.KokoroVoice
import com.ensignenterprises.audio.reader.kokoro.PacedSpeech
import com.ensignenterprises.audio.reader.kokoro.SpeechPlayback
import com.ensignenterprises.audio.reader.kokoro.SpeechSource
import com.ensignenterprises.audio.reader.kokoro.VoiceEncoder
import com.ensignenterprises.audio.reader.kokoro.paceSpeech
import com.ensignenterprises.audio.reader.kokoro.speechPlan
import com.ensignenterprises.audio.reader.kokoro.speechTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

internal const val VOICE_SCRIPT =
    "By the time we reached the lake, the morning fog had lifted. A small blue boat rocked gently by the dock. " +
        "“Can you hear that?” I asked. Somewhere across the water, a bird called twice, " +
        "and the whole valley went quiet."
internal const val VOICE_PERMISSION = "This is my voice, or I have this person’s permission."
internal const val VOICE_PREVIEW = "The last train pulled away just as the station clock struck nine."

/** Records mono speech at [VOICE_RATE], until [MAX_CLIP_SECONDS] or until onElapsed returns false. */
internal fun interface Microphone {
    suspend fun record(onElapsed: (Float) -> Boolean): FloatArray
}

internal interface VoicePlatform {
    val studio: VoiceStudio

    /** The import button's label, naming the formats this platform reads. */
    val importLabel: String

    /** Keeps the screen from being rebuilt, which would lose a recording that is only in memory. */
    @Composable
    fun KeepRecording() = Unit

    /** Returns an action that asks for the microphone if needed, then calls exactly one of these. */
    @Composable
    fun rememberMicrophone(
        onReady: () -> Unit,
        onDenied: () -> Unit,
    ): () -> Unit

    @Composable
    fun rememberAudioImport(
        onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (() -> VoiceClip) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit
}

internal class VoiceEnrollment(
    val present: () -> Boolean,
    val canRun: () -> Boolean = { true },
    val encode: (FloatArray) -> ByteArray,
)

internal fun KokoroAssets.enrollment(canRun: () -> Boolean = { true }): VoiceEnrollment =
    VoiceEnrollment(
        present = { runCatching { open("voice.onnx").close() }.isSuccess },
        canRun = canRun,
        encode = { VoiceEncoder.encode(it, this) },
    )

/** Turns speech into a voice the reader's own model can use. Callers must hold the speaker to play or record. */
internal class VoiceStudio(
    bundled: KokoroSynthesis,
    val playback: SpeechPlayback,
    private val store: CustomVoiceStore,
    private val microphone: Microphone,
    private val enrollment: VoiceEnrollment,
) {
    /** The one model the reader and previews share, offering bundled and custom voices. */
    val model: KokoroSynthesis = CustomVoiceModel(bundled, store)
    private val encoding = Mutex()

    private fun checkTemperature() {
        if (!enrollment.canRun()) throw VoiceProblem("Let your device cool down before creating or previewing a voice.")
    }

    /** False on builds or processors without the narration model or the voice encoder. */
    suspend fun supported(): Boolean =
        withContext(Dispatchers.IO) {
            runCatching { model.voices().isNotEmpty() && enrollment.present() }.getOrDefault(false)
        }

    suspend fun saved(): List<CustomVoice> =
        withContext(Dispatchers.IO) {
            runCatching(store::list).getOrDefault(emptyList())
        }

    suspend fun record(onElapsed: (Float) -> Boolean): VoiceClip = VoiceClip(microphone.record(onElapsed)).checked()

    suspend fun listen(clip: VoiceClip) {
        val samples = withContext(Dispatchers.Default) { resample(clip.samples, VOICE_RATE, KOKORO_RATE) }
        play(listOf(PacedSpeech(samples, emptyList())))
    }

    suspend fun encode(clip: VoiceClip): ByteArray =
        encoding.withLock {
            checkTemperature()
            withContext(Dispatchers.Default) {
                try {
                    enrollment.encode(clip.samples).also(::voicePack)
                } catch (error: IllegalArgumentException) {
                    throw VoiceProblem(error.message ?: "This recording can’t be used. Try another one.", error)
                }
            }
        }

    /** Plays through the real model with no system-voice fallback, which would misrepresent the result. */
    suspend fun preview(pack: ByteArray) {
        checkTemperature()
        val passages =
            withContext(Dispatchers.Default) {
                val style = voicePack(pack)
                model.prepare()
                val words = model.pronunciation().words(VOICE_PREVIEW)
                speechPlan(words.asSequence()).toList().map { piece ->
                    currentCoroutineContext().ensureActive()
                    val tokens = speechTokens(piece, model.vocabulary())
                    val raw = model.render(tokens.ids, style, BOOK_PACE)
                    paceSpeech(raw, piece, tokens, 1f)
                }
            }
        play(passages)
    }

    private suspend fun play(passages: List<PacedSpeech>) {
        val pieces = passages.iterator()
        val source =
            object : SpeechSource {
                override fun next(): PacedSpeech? = if (pieces.hasNext()) pieces.next() else null

                override val ended: Boolean get() = !pieces.hasNext()
            }
        playback.play(source) { true }
    }

    /** Cancelling can't stop a write that has started, so the finished voice is removed again. */
    suspend fun save(
        name: String,
        pack: ByteArray,
    ): CustomVoice {
        var written: CustomVoice? = null
        try {
            return withContext(Dispatchers.IO) { store.save(name, pack).also { written = it } }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { written?.let { store.remove(it.id) } }
            throw cancelled
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) { store.remove(id) }
}

private class CustomVoiceModel(
    private val bundled: KokoroSynthesis,
    private val store: CustomVoiceStore,
) : KokoroSynthesis by bundled {
    // Probing the native runtime is slow, and its answer can't change while the app runs.
    private val bundledVoices by lazy { runCatching(bundled::voices).getOrDefault(emptyList()) }

    override fun voices(): List<KokoroVoice> =
        if (bundledVoices.isEmpty()) {
            emptyList()
        } else {
            bundledVoices + runCatching(store::list).getOrDefault(emptyList()).map { KokoroVoice(it.id) }
        }

    override fun voice(id: String): ByteBuffer = if (KokoroVoice.isCustom(id)) store.pack(id) else bundled.voice(id)
}
