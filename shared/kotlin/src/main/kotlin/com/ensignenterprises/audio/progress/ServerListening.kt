package com.ensignenterprises.audio.progress

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.api.models.Recent
import com.ensignenterprises.audio.favorites.collectionEntry
import com.ensignenterprises.audio.library.ListeningHistory
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.continueEntry
import com.ensignenterprises.audio.library.entry
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.library.promote
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import retrofit2.HttpException
import java.io.IOException
import java.time.OffsetDateTime

/**
 * Recently played items and books to continue, kept on the server. What this
 * device played shows at once, on top of the server's last list, and recents
 * saved only on this phone by earlier versions move up once.
 */
internal class ServerListening(
    private val api: ProgressApi,
    private val history: ListeningHistory,
    private val preferences: ShelfPreferences,
) {
    private var listed by mutableStateOf(history.recent)
    private var listedAt by mutableLongStateOf(preferences.getLong(RECENTS_LISTED, 0))
    private var plays by mutableStateOf(preferences.plays())

    /** The server's list has every play it took before it was asked. */
    val recent: List<ShelfEntry> by derivedStateOf {
        plays
            .filter { it.sentAtMs == null || it.sentAtMs >= listedAt }
            .sortedBy(Play::atMs)
            .fold(listed) { list, play -> list.promote(play.entry) }
            .take(ListeningHistory.HISTORY_LIMIT)
    }
    var continuing by mutableStateOf<List<ShelfEntry>>(emptyList())
        private set

    /** Keeps up with the player, which records plays outside this screen. */
    suspend fun follow() =
        preferences.changes.map { preferences.getString(PLAYS, null) }.distinctUntilChanged().collect {
            plays = preferences.plays()
        }

    suspend fun refresh() {
        if (!preferences.getBoolean(RECENTS_MOVED, false) && moveDeviceRecents(history.recent)) {
            preferences.update(RECENTS_MOVED to true)
        }
        val asked = System.currentTimeMillis()
        loadLibrary { api.listRecents() }?.let { list ->
            history.cache(list.items.mapNotNull(Recent::entry).distinctBy(ShelfEntry::key))
            preferences.update(RECENTS_LISTED to asked)
            listed = history.recent
            listedAt = asked
        }
        loadLibrary { api.listProgress() }?.let { list ->
            continuing = list.items.mapNotNull { it.book?.continueEntry() }
        }
    }

    /** Sends the phone's recents oldest first, a second apart, to keep their order. */
    private suspend fun moveDeviceRecents(entries: List<ShelfEntry>): Boolean {
        val now = OffsetDateTime.now()
        entries.withIndex().reversed().forEach { (index, entry) ->
            val reached =
                try {
                    api.recordPlayed(entry, PlayedUpdate(now.minusSeconds(index + 1L)))
                    true
                } catch (error: HttpException) {
                    error.code() == HTTP_NOT_FOUND // gone from the library: skip it
                } catch (_: IOException) {
                    false
                }
            if (!reached) return false
        }
        return true
    }
}

private fun Recent.entry(): ShelfEntry? = album?.entry() ?: book?.entry() ?: track?.playedEntry()

/** A song, or the story that a spoken track is part of. */
private fun LibraryTrack.playedEntry(): ShelfEntry {
    val holder = collectionEntry()
    if (holder?.book == true) return holder
    return ShelfEntry(id, title, artist, book = false, song = true, album = holder)
}

private const val RECENTS_MOVED = "recents-moved"
private const val RECENTS_LISTED = "recents-listed"
private const val HTTP_NOT_FOUND = 404
