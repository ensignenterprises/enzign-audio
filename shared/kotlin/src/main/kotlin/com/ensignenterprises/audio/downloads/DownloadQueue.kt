package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.models.LibraryTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** What the platform decides: which URL its player asks for, and whether this connection costs money. */
internal class DownloadRules(
    val playerPath: (LibraryTrack) -> String = { it.mediaUrl },
    /** Null where every connection is free to use, such as on a computer. */
    val metered: (() -> Boolean)? = null,
)

/**
 * Fetches waiting tracks one at a time while the app runs. Without a server it
 * waits longer after each try, up to two minutes. Use it on the main thread.
 */
internal class DownloadQueue(
    private val records: DownloadRecords,
    private val tracks: TrackDownload,
    private val rules: DownloadRules,
    private val scope: CoroutineScope,
    private val patience: Duration,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val skipped = mutableSetOf<String>()
    private var worker: Job? = null
    private var fetching: Pair<String, Job>? = null
    val running get() = worker?.isActive == true

    /** Tries everything that is waiting again, at once. */
    fun resume() {
        skipped.clear()
        wake.trySend(Unit)
        if (!running) worker = scope.launch { work() }
    }

    /** Stops a track that nothing wants any more. */
    fun dropRemoved() {
        fetching?.let { (id, job) -> if (id !in records.library.tracks) job.cancel() }
    }

    private suspend fun work() {
        var wait = patience
        while (true) {
            val track = records.library.nextWaiting(skipped) ?: break
            val hold = if (mustWaitForWifi()) Hold.MOBILE_DATA else fetch(track)
            records.show { it.copy(current = null, received = 0, hold = hold) }
            val woken = hold == null || withTimeoutOrNull(wait) { wake.receive() } != null
            wait = if (woken) patience else (wait * 2).coerceAtMost(LONGEST_WAIT)
        }
        records.show { it.copy(hold = null) }
    }

    private fun mustWaitForWifi() = !records.library.mobileData && rules.metered?.invoke() == true

    /** Returns why the rest must wait, or null to go on. */
    private suspend fun fetch(track: SavedTrack): Hold? {
        records.show { it.copy(current = track.id, received = 0, hold = null) }
        // Stays null when the track is removed while it is arriving.
        var result: Fetched? = null
        val job =
            scope.launch {
                result = tracks.fetch(track) { total -> records.show { it.copy(received = total) } }
            }
        fetching = track.id to job
        job.join()
        fetching = null
        val fetched = result
        if (fetched == Fetched.Refused) skipped += track.id
        return when (fetched) {
            is Fetched.Done -> finish(fetched.track)
            Fetched.Missing -> finish(track.copy(state = SavedState.MISSING))
            Fetched.TryAgain -> Hold.NO_CONNECTION
            Fetched.NoSpace -> Hold.NO_SPACE
            Fetched.Refused, null -> null
        }
    }

    private suspend fun finish(track: SavedTrack): Hold? {
        val saved = records.change { it.with(track) }
        return if (saved) null else Hold.NO_SPACE
    }

    private companion object {
        val LONGEST_WAIT = 2.minutes
    }
}
