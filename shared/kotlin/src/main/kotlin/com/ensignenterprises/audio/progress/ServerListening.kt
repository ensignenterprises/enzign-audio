package com.ensignenterprises.audio.progress

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.PlayedUpdate
import com.ensignenterprises.audio.api.models.Recent
import com.ensignenterprises.audio.library.ListeningHistory
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.continueEntry
import com.ensignenterprises.audio.library.entry
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.platform.ShelfPreferences
import retrofit2.HttpException
import java.io.IOException
import java.time.OffsetDateTime

/**
 * Recently played items and books to continue, kept on the server. The
 * phone's own list shows until the server answers, and recents saved only on
 * this phone move up once.
 */
internal class ServerListening(
    private val api: ProgressApi,
    private val history: ListeningHistory,
    private val preferences: ShelfPreferences,
) {
    var recent by mutableStateOf(history.recent)
        private set
    var continuing by mutableStateOf<List<ShelfEntry>>(emptyList())
        private set

    suspend fun refresh() {
        if (!preferences.getBoolean(RECENTS_MOVED, false) && moveDeviceRecents(history.recent)) {
            preferences.update(RECENTS_MOVED to true)
        }
        loadLibrary { api.listRecents() }?.let { list ->
            recent = list.items.mapNotNull(Recent::entry)
            history.cache(recent)
        }
        loadLibrary { api.listProgress() }?.let { list ->
            continuing = list.items.mapNotNull { it.book?.continueEntry() }
        }
    }

    suspend fun listened(entry: ShelfEntry) {
        history.listened(entry)
        recent = history.recent
        loadLibrary { api.recordPlayed(entry) }
    }

    /** Sends the phone's recents oldest first, a second apart, to keep their order. */
    private suspend fun moveDeviceRecents(entries: List<ShelfEntry>): Boolean {
        val now = OffsetDateTime.now()
        entries.withIndex().reversed().forEach { (index, entry) ->
            val reached =
                try {
                    api.markPlayed(entry.kind, entry.id, PlayedUpdate(now.minusSeconds(index + 1L)))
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

/**
 * Tells the server the entry was just played. Retrofit rejects a null body
 * before sending, and the generated default is null, so this sends an empty
 * update and the server records its own time.
 */
internal suspend fun ProgressApi.recordPlayed(entry: ShelfEntry) = markPlayed(entry.kind, entry.id, PlayedUpdate())

private val ShelfEntry.kind get() = if (book) FavoriteKind.book else FavoriteKind.album

private fun Recent.entry(): ShelfEntry? = album?.entry() ?: book?.entry()

private const val RECENTS_MOVED = "recents-moved"
private const val HTTP_NOT_FOUND = 404
