package com.ensignenterprises.audio.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.FavoritesApi
import com.ensignenterprises.audio.api.models.Favorite
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.entry
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException

/**
 * The profile's favorites, kept on the server. Favorites saved only on this
 * phone by earlier versions move up once, the first time the server answers.
 */
internal class ServerFavorites(
    private val api: FavoritesApi,
    private val deviceFavorites: () -> List<ShelfEntry>,
    private val forgetDeviceFavorites: () -> Unit,
) {
    var items by mutableStateOf<List<Favorite>>(emptyList())
        private set
    var failed by mutableStateOf(false)
        private set
    private val pending = mutableStateMapOf<String, Boolean>()

    /** How many taps on each favorite are still being saved. */
    private val saving = mutableMapOf<String, Int>()
    private val turn = Mutex()
    private var saves = 0

    val shelf: List<ShelfEntry> get() = items.mapNotNull { it.album?.entry() ?: it.book?.entry() }
    val tracks: List<LibraryTrack> get() = items.mapNotNull { it.track }

    fun contains(
        kind: FavoriteKind,
        id: String,
    ): Boolean = pending["$kind/$id"] ?: items.any { it.kind == kind && it.id == id }

    suspend fun refresh() {
        if (moveDeviceFavorites(deviceFavorites(), api::addFavorite)) forgetDeviceFavorites()
        failed = !reload()
    }

    /** A list asked for before a save finished can't know of it, so it is left out. */
    private suspend fun reload(): Boolean {
        val before = saves
        val list = loadLibrary { api.listFavorites() } ?: return false
        if (before == saves) {
            items = list.items
            pending.keys.retainAll(saving.keys)
        }
        return true
    }

    /** Flips a favorite at once and settles it when the server answers. */
    suspend fun toggle(
        kind: FavoriteKind,
        id: String,
    ) {
        val key = "$kind/$id"
        val wanted = !contains(kind, id)
        pending[key] = wanted
        saving[key] = (saving[key] ?: 0) + 1
        val saved =
            try {
                // In turn, so that the last of two quick taps also reaches the server last.
                turn.withLock {
                    loadLibrary {
                        if (wanted) api.addFavorite(kind, id) else api.removeFavorite(kind, id)
                    } != null
                }
            } finally {
                val left = saving.getValue(key) - 1
                if (left == 0) saving -= key else saving[key] = left
            }
        failed = !saved
        if (saved) {
            saves++
            // If the list doesn't load, what was tapped stays until it does.
            reload()
        } else if (key !in saving) {
            pending.remove(key)
        }
    }
}

/**
 * Adds each device-only favorite on the server. Items no longer in the
 * library are dropped. Returns false, to try again later, if the server
 * could not be reached.
 */
internal suspend fun moveDeviceFavorites(
    entries: List<ShelfEntry>,
    add: suspend (FavoriteKind, String) -> Unit,
): Boolean {
    entries.forEach { entry ->
        val reached =
            try {
                add(if (entry.book) FavoriteKind.book else FavoriteKind.album, entry.id)
                true
            } catch (error: HttpException) {
                error.code() == HTTP_NOT_FOUND
            } catch (_: IOException) {
                false
            }
        if (!reached) return false
    }
    return true
}

private const val HTTP_NOT_FOUND = 404
