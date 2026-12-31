package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.models.LibraryTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
 * waits longer after each try, up to two minutes. A track that the server
 * can't send, or that doesn't fit, is set aside so the others still arrive.
 * Use it on the main thread.
 */
internal class DownloadQueue(
    private val records: DownloadRecords,
    private val tracks: TrackDownload,
    private val rules: DownloadRules,
    private val scope: CoroutineScope,
    private val patience: Duration,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val aside = mutableMapOf<String, Hold>()
    private val broken = mutableMapOf<String, Int>()
    private var worker: Job? = null
    private var fetching: Pair<String, Job>? = null
    val running get() = worker?.isActive == true

    /** Tries everything that is waiting again, at once. */
    fun resume() {
        aside.clear()
        broken.clear()
        wake.trySend(Unit)
        if (!running) worker = scope.launch { work() }
    }

    /** Stops the track that is arriving if nothing wants it any more, or if it has to wait for Wi-Fi. */
    suspend fun stopUnwanted() {
        val (id, job) = fetching ?: return
        if (id !in records.library.tracks || mustWaitForWifi()) job.cancelAndJoin()
    }

    private suspend fun work() {
        var wait = patience
        while (true) {
            val track = records.library.nextWaiting(aside.keys)
            val hold =
                when {
                    track != null && mustWaitForWifi() -> Hold.MOBILE_DATA
                    track != null -> fetch(track)
                    records.library.nextWaiting(emptySet()) == null -> break
                    Hold.NO_SPACE in aside.values -> Hold.NO_SPACE
                    else -> Hold.SERVER_TROUBLE
                }
            records.show { it.copy(current = null, received = 0, hold = hold) }
            if (track == null) {
                withTimeoutOrNull(patience * TROUBLE_PATIENCE) { wake.receive() }
                aside.clear()
            } else {
                val woken = hold == null || withTimeoutOrNull(wait) { wake.receive() } != null
                wait = if (woken) patience else (wait * 2).coerceAtMost(LONGEST_WAIT)
            }
        }
        records.show { it.copy(hold = null) }
    }

    /** Whether this connection costs money and nobody allowed that. */
    fun mustWaitForWifi() = !records.library.mobileData && rules.metered?.invoke() == true

    /** Returns why the rest must wait, or null to go on. */
    private suspend fun fetch(track: SavedTrack): Hold? {
        records.show { it.copy(current = track.id, received = 0, hold = null) }
        // Stays null when the track was stopped while it was arriving.
        var result: Fetched? = null
        val job =
            scope.launch {
                result = tracks.fetch(track) { total -> records.show { it.copy(received = total) } }
            }
        fetching = track.id to job
        job.join()
        fetching = null
        return when (val fetched = result) {
            is Fetched.Done -> finish(fetched.track)
            Fetched.Missing -> finish(track.copy(state = SavedState.MISSING))
            Fetched.Failed -> setAside(track, Hold.SERVER_TROUBLE)
            is Fetched.Broken -> afterBreak(track, fetched.progressed)
            Fetched.Offline -> Hold.NO_CONNECTION
            // A smaller one may still fit.
            Fetched.NoSpace -> setAside(track, Hold.NO_SPACE)
            null -> null
        }
    }

    private suspend fun finish(track: SavedTrack): Hold? {
        broken -= track.id
        val saved = records.change { it.with(track) }
        return if (saved) null else Hold.NO_SPACE
    }

    /** Lets the others go first. [reason] shows once nothing else is left to fetch. */
    private fun setAside(
        track: SavedTrack,
        reason: Hold,
    ): Hold? {
        aside[track.id] = reason
        return null
    }

    /**
     * One break is likely the network's. After several the others get a turn,
     * because the connection may break over this file alone.
     */
    private fun afterBreak(
        track: SavedTrack,
        progressed: Boolean,
    ): Hold? {
        val times = if (progressed) 0 else (broken[track.id] ?: 0) + 1
        broken[track.id] = times
        return if (times >= BREAKS) setAside(track, Hold.SERVER_TROUBLE) else Hold.NO_CONNECTION
    }

    private companion object {
        val LONGEST_WAIT = 2.minutes
        const val TROUBLE_PATIENCE = 60
        const val BREAKS = 3
    }
}
