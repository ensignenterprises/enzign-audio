package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.PlaybackProgress
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.Closeable

internal interface Narrator : Closeable {
    suspend fun voices(): List<String>

    /** Returns after the local engine finishes this passage. Cancellation stops speech. */
    suspend fun speak(
        voice: String,
        text: String,
    )
}

/** A hardware Play command can restart the library while the reader is visible. */
internal suspend fun withSpeechOwner(
    player: PlaybackEngine?,
    speak: suspend () -> Unit,
) {
    if (player == null) return speak()
    if (!player.currentProgress().showPlay) player.togglePlayback()
    withTimeout(PAUSE_TIMEOUT) { player.progress.first { it.showPlay } }
    stopSpeechOnPlayback(player.progress, speak)
}

internal suspend fun stopSpeechOnPlayback(
    progress: StateFlow<PlaybackProgress>,
    speak: suspend () -> Unit,
) {
    coroutineScope {
        val speech = launch { speak() }
        val listener =
            launch {
                progress.first { !it.showPlay }
                speech.cancel()
            }
        speech.join()
        listener.cancel()
    }
}

private const val PAUSE_TIMEOUT = 5000L
