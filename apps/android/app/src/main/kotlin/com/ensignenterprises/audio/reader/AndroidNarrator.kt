package com.ensignenterprises.audio.reader

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.speech.tts.UtteranceProgressListener
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal class AndroidNarrator(
    application: AudioApplication,
) : Narrator {
    private val owner = application.audible
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(application) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val offline by lazy {
        engine.voices.orEmpty()
            .filterNot { it.isNetworkConnectionRequired || "notInstalled" in it.features.orEmpty() }
            .sortedWith(compareByDescending<Voice> { it.locale.language == Locale.getDefault().language }
                .thenByDescending { it.quality })
            .associateBy { "${it.locale.displayLanguage} · ${it.name}" }
    }

    override suspend fun voices(): List<String> = if (ready.await()) offline.keys.toList() else emptyList()

    override suspend fun speak(voice: String, text: String) = coroutineScope {
        val done = CompletableDeferred<Unit>()
        val id = UUID.randomUUID().toString()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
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
        owner.claim(AudibleSource.READER)
        val watch = launch {
            owner.claims.first { it?.source != AudibleSource.READER }
            done.completeExceptionally(IOException())
        }
        try {
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) throw IOException()
            done.await()
        } finally {
            watch.cancel()
            if (!done.isCompleted || owner.claims.value?.source != AudibleSource.READER) engine.stop()
        }
    }

    override fun close() {
        engine.stop()
        engine.shutdown()
    }
}
