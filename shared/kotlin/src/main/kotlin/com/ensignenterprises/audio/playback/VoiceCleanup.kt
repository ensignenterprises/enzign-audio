package com.ensignenterprises.audio.playback

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.CleanVoiceRequest
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Switches a story between its original and cleaned recording. The story
 * pauses until the server has cleaned enough to go on from the same place.
 * Pressing play meanwhile keeps the original going until then.
 */
@Stable
internal class VoiceCleanup(
    private val player: PlaybackEngine,
    private val library: LibraryApi,
    private val voices: CleanVoices,
    private val scope: CoroutineScope,
) {
    /** The story being prepared. */
    var preparing by mutableStateOf<String?>(null)
        private set

    /** The story that could not be cleaned. */
    var failed by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null
    private var resume = false

    fun isOn(book: String): Boolean = book in voices

    fun turnOn() {
        val now = player.currentProgress()
        val book = now.item?.bookId ?: return
        if (preparing == book) return
        job?.cancel()
        failed = null
        preparing = book
        resume = !now.showPlay
        if (resume) player.togglePlayback()
        job =
            scope.launch {
                // The desktop player pauses on its own thread. Its old state would look like a press of play.
                if (resume) withTimeoutOrNull(PAUSE_MS) { player.progress.first { it.showPlay } }
                prepare(book)
                preparing = null
            }
    }

    /** Plays the original until the cleaned recording is ready. */
    fun keepListening() {
        if (player.currentProgress().showPlay) player.togglePlayback()
    }

    /** Plays the original again, or stops waiting for the cleaned recording. */
    fun turnOff() {
        job?.cancel()
        failed = null
        val waiting = preparing != null
        preparing = null
        val now = player.currentProgress()
        val book = now.item?.bookId ?: return
        if (waiting) {
            if (resume && now.showPlay) player.togglePlayback()
        } else if (book in voices) {
            voices.set(book, false)
            player.reload(now.positionMs)
        }
    }

    private suspend fun prepare(book: String) {
        var misses = 0
        while (misses < MAX_MISSES && player.currentProgress().item?.bookId == book) {
            when (switchIfReady(book)) {
                true -> return
                false -> misses = 0
                null -> {
                    misses++
                    delay(RETRY_MS)
                }
            }
        }
        val now = player.currentProgress()
        if (now.item?.bookId == book) {
            failed = book
            if (resume && now.showPlay) player.togglePlayback()
        }
    }

    /** Asks about the listener's place and goes on there once it is ready. Null means no answer. */
    private suspend fun switchIfReady(book: String): Boolean? {
        val asked = player.currentProgress()
        val part = asked.item?.id.orEmpty()
        // The listener took over by pressing play, so pausing is theirs too.
        if (!asked.showPlay) resume = false
        val from = asked.startingPoint()
        val answer = loadLibrary { library.prepareCleanVoice(part, CleanVoiceRequest(from)) }
        val now = player.currentProgress()
        val at = now.startingPoint()
        val same = now.item?.bookId == book && now.item?.id == part && abs(at - from) < READY_MS
        val ready = answer?.ready == true && same
        if (ready) {
            voices.set(book, true)
            player.reload(at)
            if (resume && now.showPlay) player.togglePlayback()
        }
        return if (answer == null) null else ready
    }

    /** After the pause, repeat the last words. Someone who kept listening doesn't need them. */
    private fun PlaybackProgress.startingPoint(): Long {
        val rewind = if (showPlay && resume) REWIND_MS else 0
        return (positionMs - rewind).coerceAtLeast(0)
    }

    private companion object {
        const val REWIND_MS = 3000L

        // The server promises five seconds from the position it was asked about.
        const val READY_MS = 4000L
        const val PAUSE_MS = 2000L
        const val RETRY_MS = 1500L
        const val MAX_MISSES = 3
    }
}
