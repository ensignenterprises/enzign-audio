package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.playback.artworkKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Why nothing is being downloaded although something is waiting. */
internal enum class Hold { NO_CONNECTION, MOBILE_DATA, NO_SPACE }

internal data class DownloadsState(
    val library: SavedLibrary = SavedLibrary(),
    /** The track arriving now and how much of it has. */
    val current: String? = null,
    val received: Long = 0,
    val hold: Hold? = null,
)

/** What the platform decides: which URL its player asks for, and whether this connection costs money. */
internal class DownloadRules(
    val playerPath: (LibraryTrack) -> String = { it.mediaUrl },
    /** Null where every connection is free to use, such as on a computer. */
    val metered: (() -> Boolean)? = null,
)

/**
 * Keeps albums, stories and playlists of one paired server on this device, a
 * file at a time while the app runs. What was chosen survives a restart.
 */
internal class Downloads(
    private val folder: DownloadFolder,
    private val library: LibraryApi,
    private val playlists: PlaylistsApi,
    calls: Call.Factory,
    private val scope: CoroutineScope,
    private val rules: DownloadRules = DownloadRules(),
    private val patience: Duration = 5.seconds,
) {
    private val tracks = TrackDownload(folder, calls)
    private val changing = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val skipped = mutableSetOf<String>()
    private val mutableState = MutableStateFlow(DownloadsState(folder.library))
    private var worker: Job? = null
    private var fetching: Pair<String, Job>? = null
    val state: StateFlow<DownloadsState> = mutableState.asStateFlow()
    val asksAboutMobileData get() = rules.metered != null

    /** Goes on where the last run stopped and picks up what changed on the server. */
    fun start() {
        if (folder.library.collections.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) { folder.sweep() }
            resume()
            folder.library.collections.forEach { keep(it.kind, it.id) }
        }
    }

    /** Returns false when the server can't say what is in it. */
    suspend fun add(
        kind: SavedKind,
        id: String,
    ): Boolean = keep(kind, id, isNew = true)

    fun remove(key: String) {
        scope.launch {
            change { it.without(key) }
            fetching?.let { (id, job) -> if (id !in folder.library.tracks) job.cancel() }
        }
    }

    fun useMobileData(allowed: Boolean) {
        scope.launch {
            change { it.copy(mobileData = allowed) }
            resume()
        }
    }

    /** Tries again now, as when the connection changed. */
    fun resume() {
        skipped.clear()
        wake.trySend(Unit)
        if (worker?.isActive != true) worker = scope.launch { work() }
    }

    private suspend fun keep(
        kind: SavedKind,
        id: String,
        isNew: Boolean = false,
    ): Boolean {
        val detail = loadLibrary { detail(kind, id) } ?: return false
        val wanted = detail.tracks.distinctBy { it.id }
        val collection = SavedCollection(kind, id, detail.title, detail.artist, wanted.map { it.id })
        // Someone may have removed it while the server was answering.
        if (!isNew && folder.library.collection(collection.key) == null) return true
        val kept =
            change(before = { folder.saveAnswer(checkNotNull(detailPath(collection.key)), detail.json) }) { library ->
                library.with(collection, wanted.map { SavedTrack(it.id, it.title, rules.playerPath(it)) })
            }
        if (kept) {
            resume()
            detail.covers.forEach { saveCover(it) }
        }
        return kept
    }

    private class Detail(
        val title: String,
        val artist: String?,
        val tracks: List<LibraryTrack>,
        val covers: Set<String>,
        val json: ByteArray,
    )

    private suspend fun detail(
        kind: SavedKind,
        id: String,
    ): Detail =
        when (kind) {
            SavedKind.ALBUM ->
                library.getLibraryAlbum(id).let {
                    Detail(it.album.title, it.album.artist, it.tracks, setOf("album/$id"), json(it, LibraryAlbumDetail::class.java))
                }
            SavedKind.BOOK ->
                library.getLibraryBook(id).let {
                    val author = it.book.author ?: it.book.artist
                    Detail(it.book.title, author, it.parts, setOf("book/$id"), json(it, LibraryBookDetail::class.java))
                }
            SavedKind.PLAYLIST ->
                playlists.getPlaylist(id).let { list ->
                    val tracks = list.items.mapNotNull { it.track }
                    val covers = tracks.mapTo(LinkedHashSet()) { artworkKey(it.id, it.albumId, it.bookId) }
                    Detail(list.playlist.name, null, tracks, covers, json(list, PlaylistDetail::class.java))
                }
        }

    private fun <T> json(
        value: T,
        type: Class<T>,
    ): ByteArray = Serializer.moshi.adapter(type).toJson(value).toByteArray()

    private suspend fun saveCover(item: String) {
        val path = coverPath(item)
        if (folder.answer(path).exists()) return
        val picture = loadLibrary { library.getLibraryCover(item.substringBefore('/'), item.substringAfter('/')) } ?: return
        withContext(Dispatchers.IO) {
            try {
                folder.saveAnswer(path, picture.use { it.bytes() })
            } catch (_: IOException) {
                // The page draws its own cover instead.
            }
        }
    }

    /** Applies one change at a time. Returns false when it can't be saved, as on a full disk. */
    private suspend fun change(
        before: () -> Unit = {},
        edit: (SavedLibrary) -> SavedLibrary,
    ): Boolean =
        changing.withLock {
            val saved =
                withContext(Dispatchers.IO) {
                    try {
                        before()
                        folder.save(edit(folder.library))
                        true
                    } catch (_: IOException) {
                        false
                    }
                }
            mutableState.update { it.copy(library = folder.library, hold = if (saved) it.hold else Hold.NO_SPACE) }
            saved
        }

    private suspend fun work() {
        var wait = patience
        while (true) {
            val track = folder.library.nextWaiting(skipped) ?: break
            val hold = if (mustWaitForWifi()) Hold.MOBILE_DATA else download(track)
            mutableState.update { it.copy(current = null, received = 0, hold = hold) }
            if (hold == null) {
                wait = patience
            } else {
                val woken = withTimeoutOrNull(wait) { wake.receive() } != null
                wait = if (woken) patience else (wait * 2).coerceAtMost(LONGEST_WAIT)
            }
        }
        mutableState.update { it.copy(hold = null) }
    }

    private fun mustWaitForWifi() = !folder.library.mobileData && rules.metered?.invoke() == true

    /** Returns why the rest must wait, or null to go on. */
    private suspend fun download(track: SavedTrack): Hold? {
        mutableState.update { it.copy(current = track.id, received = 0, hold = null) }
        var result: Fetched? = null
        val job =
            scope.launch {
                result = tracks.fetch(track) { total -> mutableState.update { it.copy(received = total) } }
            }
        fetching = track.id to job
        job.join()
        fetching = null
        return when (val fetched = result) {
            is Fetched.Done -> finish(fetched.track)
            Fetched.Missing -> finish(track.copy(state = SavedState.MISSING))
            Fetched.Refused -> {
                skipped += track.id
                null
            }
            Fetched.TryAgain -> Hold.NO_CONNECTION
            Fetched.NoSpace -> Hold.NO_SPACE
            // Removed while it was arriving.
            null -> null
        }
    }

    private suspend fun finish(track: SavedTrack): Hold? = if (change { it.with(track) }) null else Hold.NO_SPACE

    private companion object {
        val LONGEST_WAIT = 2.minutes
    }
}
