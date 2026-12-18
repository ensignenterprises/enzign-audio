package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.PlaybackProgress
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

internal interface Narrator : Closeable {
    val reportsWords: Boolean get() = true

    suspend fun voices(): List<String>

    /** Returns after the local engine finishes this passage. Cancellation stops speech. */
    suspend fun speak(
        voice: String,
        text: String,
        speed: Float,
        onWord: (Int) -> Unit,
    )
}

/** A hardware Play command can restart the library while the reader is visible. */
internal suspend fun withSpeechOwner(
    player: PlaybackEngine?,
    speak: suspend () -> Unit,
): Boolean {
    if (player == null) {
        speak()
        return false
    }
    if (!player.currentProgress().showPlay) player.togglePlayback()
    check(withTimeoutOrNull(PAUSE_TIMEOUT) { player.progress.first { it.showPlay } } != null)
    return stopSpeechOnPlayback(player.progress, speak)
}

internal suspend fun stopSpeechOnPlayback(
    progress: StateFlow<PlaybackProgress>,
    speak: suspend () -> Unit,
): Boolean =
    coroutineScope {
        var interrupted = false
        val speech = launch { speak() }
        val listener =
            launch {
                progress.first { !it.showPlay }
                interrupted = true
                speech.cancel()
            }
        speech.join()
        listener.cancel()
        interrupted
    }

private const val PAUSE_TIMEOUT = 5000L
