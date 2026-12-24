package com.ensignenterprises.audio.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.connection.DeviceConnection
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The full lists of one server, kept while the app is open so that a tab doesn't load again. */
internal class SongLists(
    connection: DeviceConnection,
) {
    private val music = SongList(connection, spoken = false)
    private val stories = SongList(connection, spoken = true)

    fun of(spoken: Boolean) = if (spoken) stories else music
}

/** Every song, or every part of every story. */
internal class SongList(
    private val connection: DeviceConnection,
    private val spoken: Boolean,
) {
    var songs by mutableStateOf<List<LibrarySong>>(emptyList())
        private set

    /** Whether [songs] is a whole list, from the server or from the last visit. */
    var complete by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var checked: TimeMark? = null
    private var seenChanges = 0

    /** [changes] counts what this app changed in the library. */
    suspend fun refresh(changes: Int) {
        if (changes != seenChanges) {
            seenChanges = changes
            checked = null
            complete = false
            songs = emptyList()
        }
        if (!complete) {
            connection.savedLibrary?.let { api -> loadLibrary { api.allSongs(spoken) {} } }?.let {
                songs = it
                complete = true
            }
        }
        if (checked?.let { it.elapsedNow() < CHECK_AGAIN } == true) return
        failed = false
        val current = loadLibrary { connection.library.allSongs(spoken) { if (!complete) songs = it } }
        if (current == null) {
            failed = !complete
        } else {
            if (current != songs) songs = current
            complete = true
            checked = TimeSource.Monotonic.markNow()
        }
    }
}

/**
 * Loads every page, and shows the first one while the others arrive. Asks for large pages, because
 * each one waits for the one before it. An older server ignores that and sends [PAGE_SIZE] songs.
 */
private suspend fun LibraryApi.allSongs(
    spoken: Boolean,
    first: (List<LibrarySong>) -> Unit,
): List<LibrarySong> {
    val kind = if (spoken) LibraryApi.KindListLibraryMusic.spoken else LibraryApi.KindListLibraryMusic.music
    val songs = linkedMapOf<String, LibrarySong>()
    var after: String? = null
    do {
        val page = listLibraryMusic(limit = PAGE_SIZE, after = after, kind = kind, bulk = true)
        page.items.filter { (it.track.bookId != null) == spoken }.forEach { songs[it.track.id] = it }
        if (after == null) first(songs.values.toList())
        val next = page.nextAfter ?: break
        if (next.isEmpty() || next == after) throw IOException("Invalid folder page")
        after = next
    } while (true)
    return songs.values.toList()
}

private const val PAGE_SIZE = 100
private val CHECK_AGAIN = 5.minutes
