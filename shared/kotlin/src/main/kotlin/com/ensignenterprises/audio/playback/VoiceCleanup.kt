package com.ensignenterprises.audio.playback

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.CleanVoiceRequest
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.io.IOException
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
    /** Null until the server answers. A saved choice can still be turned off. */
    var capable by mutableStateOf<Boolean?>(null)

    /** The story being prepared. */
    var preparing by mutableStateOf<String?>(null)
        private set

    /** The story that could not be cleaned. */
    var failed by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    /** The story was playing, and only cleaning paused it. */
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
                val listener =
                    launch {
                        player.progress.first { !it.showPlay }
                        takeOver()
                    }
                prepare(book)
                listener.cancel()
                preparing = null
            }
    }

    /** Plays the original until the cleaned recording is ready. */
    fun keepListening() {
        takeOver()
        if (player.currentProgress().showPlay) player.togglePlayback()
    }

    /** Once a listener has pressed play, pausing again is up to them. */
    private fun takeOver() {
        resume = false
    }

    /** Plays the original again, or stops waiting for the cleaned recording. */
    fun turnOff() {
        val now = player.currentProgress()
        val book = now.item?.bookId
        failed = null
        if (preparing != null && (book == null || preparing == book)) {
            stopWaiting()
        } else if (book != null && book in voices) {
            voices.set(book, false)
            player.reload(now.positionMs)
        }
    }

    /** Goes on with the original if the story is still paused for cleaning. */
    fun stopWaiting() {
        val book = preparing ?: return
        job?.cancel()
        preparing = null
        val now = player.currentProgress()
        if (resume && now.showPlay && now.item?.bookId == book) player.togglePlayback()
    }

    private suspend fun prepare(book: String) {
        var misses = 0
        while (misses < MAX_MISSES && player.currentProgress().item?.bookId == book) {
            when (switchIfReady(book)) {
                Answer.READY -> return
                Answer.WAIT -> misses = 0
                Answer.REFUSED -> misses = MAX_MISSES
                Answer.MISSED -> {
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

    /** Asks about the listener's place and goes on there once it is ready. */
    private suspend fun switchIfReady(book: String): Answer {
        val asked = player.currentProgress()
        val part = asked.item?.id.orEmpty()
        val from = asked.startingPoint()
        val answer = ask(part, from)
        val now = player.currentProgress()
        val at = now.startingPoint()
        val same = now.item?.bookId == book && now.item?.id == part && abs(at - from) < READY_MS
        if (answer != Answer.READY) return answer
        if (same) {
            voices.set(book, true)
            player.reload(at)
            if (resume && now.showPlay) player.togglePlayback()
        }
        return if (same) Answer.READY else Answer.WAIT
    }

    private suspend fun ask(
        part: String,
        from: Long,
    ): Answer =
        try {
            if (library.prepareCleanVoice(part, CleanVoiceRequest(from)).ready) Answer.READY else Answer.WAIT
        } catch (_: HttpException) {
            Answer.REFUSED
        } catch (_: JsonDataException) {
            Answer.REFUSED
        } catch (_: IOException) {
            Answer.MISSED
        }

    /** After the pause, repeat the last words. Someone who kept listening doesn't need them. */
    private fun PlaybackProgress.startingPoint(): Long {
        val rewind = if (showPlay && resume) REWIND_MS else 0
        return (positionMs - rewind).coerceAtLeast(0)
    }

    /** REFUSED is the server's own answer. MISSED means that none arrived. */
    private enum class Answer { READY, WAIT, REFUSED, MISSED }

    private companion object {
        const val REWIND_MS = 3000L

        // The server promises five seconds from the position it was asked about.
        const val READY_MS = 4000L
        const val PAUSE_MS = 2000L
        const val RETRY_MS = 1500L
        const val MAX_MISSES = 3
    }
}

internal fun VoiceCleanup.canToggle(book: String): Boolean = capable == true || isOn(book)
