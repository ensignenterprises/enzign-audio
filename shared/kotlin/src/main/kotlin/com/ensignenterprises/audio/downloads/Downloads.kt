package com.ensignenterprises.audio.downloads

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps albums, stories and playlists of one paired server on this device.
 * What was chosen survives a restart and follows changes on the server.
 */
internal class Downloads(
    private val folder: DownloadFolder,
    private val source: DownloadSource,
    private val scope: CoroutineScope,
    private val rules: DownloadRules = DownloadRules(),
    patience: Duration = 5.seconds,
) {
    private val records = DownloadRecords(folder)
    private val queue = DownloadQueue(records, TrackDownload(folder, source), rules, scope, patience)
    val state: StateFlow<DownloadsState> get() = records.state
    val waitsForWifi get() = queue.mustWaitForWifi()
    val asksAboutMobileData get() = rules.metered != null

    /** Goes on where the last run stopped and picks up what changed on the server. */
    fun start() {
        scope.launch {
            records.sweep()
            queue.resume()
            records.library.collections.forEach { saved ->
                source.detail(saved.kind, saved.id)?.let { keep(saved.kind, saved.id, it, isNew = false) }
            }
        }
    }

    /**
     * Returns false when the server can't say what is in it, or this device
     * can't save it. It goes on when the caller leaves the page.
     */
    suspend fun add(
        kind: SavedKind,
        id: String,
    ): Boolean = scope.async { source.detail(kind, id)?.let { keep(kind, id, it, isNew = true) } ?: false }.await()

    fun remove(key: String) {
        scope.launch {
            records.change { it.without(key) }
            queue.stopUnwanted()
            // Windows can't delete a file that was still being written.
            records.sweep()
            // What didn't fit may fit now.
            if (queue.running) queue.resume()
        }
    }

    fun useMobileData(allowed: Boolean) {
        scope.launch {
            records.change { it.copy(mobileData = allowed) }
            queue.stopUnwanted()
            queue.resume()
        }
    }

    /** Tries again at once if something is waiting. Any thread may call it. */
    fun networkChanged() {
        scope.launch {
            queue.stopUnwanted()
            if (queue.running) queue.resume()
        }
    }

    private suspend fun keep(
        kind: SavedKind,
        id: String,
        detail: CollectionDetail,
        isNew: Boolean,
    ): Boolean {
        val wanted = detail.tracks.distinctBy { it.id }
        val collection = SavedCollection(kind, id, detail.title, detail.artist, wanted.map { it.id }, detail.covers)
        // Someone may have removed it while the server was answering.
        val gone = { !isNew && records.library.collection(collection.key) == null }
        val saveDetail = {
            if (!gone()) folder.saveAnswer(checkNotNull(detailPath(collection.key)), detail.json)
        }
        val kept =
            records.change(saveDetail) { library ->
                val tracks = wanted.map { SavedTrack(it.id, it.title, rules.playerPath(it)) }
                if (gone()) library else library.with(collection, tracks)
            }
        if (kept) {
            queue.resume()
            detail.covers.forEach { saveCover(it) }
        }
        return kept
    }

    private suspend fun saveCover(item: String) {
        val path = coverPath(item)
        val wanted = { path in records.library.answers }
        if (!wanted() || folder.answer(path).exists()) return
        val picture = source.cover(item) ?: return
        withContext(Dispatchers.IO) {
            try {
                if (wanted()) folder.saveAnswer(path, picture)
            } catch (_: IOException) {
                // The page draws its own cover instead.
            }
        }
    }
}
