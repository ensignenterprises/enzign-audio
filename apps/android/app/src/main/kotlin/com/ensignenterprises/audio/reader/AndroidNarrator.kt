package com.ensignenterprises.audio.reader

import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.speech.tts.UtteranceProgressListener
import com.ensignenterprises.audio.AudioApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal class AndroidNarrator(
    application: AudioApplication,
) : Narrator {
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(application) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val offline by lazy {
        engine.voices.orEmpty()
            // A name ending in "-language" stands for a voice that another entry names.
            .filterNot {
                val missing = "notInstalled" in it.features.orEmpty()
                it.isNetworkConnectionRequired || missing || it.name.endsWith("-language")
            }
            .sortedWith(compareByDescending<Voice> { it.locale.language == Locale.getDefault().language }
                .thenByDescending { it.locale.country == Locale.getDefault().country }
                .thenByDescending { it.quality })
            .associateBy { "${it.locale.displayLanguage} · ${it.name}" }
    }

    override suspend fun voices(): List<String> = if (ready.await()) offline.keys.toList() else emptyList()

    override suspend fun fallbackVoice(language: String?): String? {
        if (!ready.await()) return null
        return offline.entries.firstOrNull { language == null || it.value.locale.language == language }?.key
    }

    override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) = coroutineScope {
        val events = this
        val done = CompletableDeferred<Unit>()
        val id = UUID.randomUUID().toString()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onRangeStart(utteranceId: String, start: Int, end: Int, frame: Int) {
                if (id == utteranceId) events.launch { if (!done.isCompleted) onWord(start) }
            }
            override fun onDone(utteranceId: String) {
                if (id == utteranceId) done.complete(Unit)
            }
            @Deprecated("Platform callback")
            override fun onError(utteranceId: String) {
                if (id == utteranceId) done.completeExceptionally(IOException())
            }
            override fun onStop(utteranceId: String, interrupted: Boolean) {
                if (id == utteranceId) done.completeExceptionally(IOException())
            }
        })
        if (engine.setVoice(offline.getValue(voice)) != TextToSpeech.SUCCESS) throw IOException()
        engine.setSpeechRate(speed)
        engine.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        try {
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) throw IOException()
            done.await()
        } finally {
            if (!done.isCompleted) engine.stop()
        }
    }

    override fun close() {
        engine.stop()
        engine.shutdown()
    }
}
