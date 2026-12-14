package com.ensignenterprises.audio.library

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.PART_PREFIX
import com.ensignenterprises.audio.progress.POSITION_PREFIX
import com.ensignenterprises.audio.progress.UPDATED_PREFIX
import org.json.JSONArray
import org.json.JSONException

internal data class ShelfEntry(
    val id: String,
    val title: String,
    val artist: String?,
    val book: Boolean,
    val count: Int = 0,
) {
    val key get() = if (book) "book/$id" else "album/$id"
}

internal fun LibraryAlbum.entry() = ShelfEntry(id, title, artist, false, trackCount)

internal fun LibraryBook.entry() = ShelfEntry(id, title, artist, true, partCount)

internal fun List<ShelfEntry>.promote(entry: ShelfEntry) = listOf(entry) + filterNot { it.key == entry.key }

internal class ListeningHistory(
    private val preferences: SharedPreferences,
) {
    var recent by mutableStateOf(read("recent"))
        private set

    /** Favorites saved on this phone before they moved to the server. */
    val deviceFavorites get() = read("favorites")

    fun listened(entry: ShelfEntry) {
        recent = recent.promote(entry).take(HISTORY_LIMIT)
        save("recent", recent)
    }

    fun forgetDeviceFavorites() {
        preferences.edit().remove("favorites").apply()
    }

    /** Replaces the cached recents with the server's list. */
    fun cache(entries: List<ShelfEntry>) {
        recent = entries.take(HISTORY_LIMIT)
        save("recent", recent)
    }

    /** Where this phone last was in a book, if anywhere. */
    fun position(entry: ShelfEntry): BookPosition? {
        val part = preferences.getString(PART_PREFIX + entry.id, null)?.takeIf { it.isNotEmpty() } ?: return null
        return BookPosition(
            entry.id,
            part,
            preferences.getLong(POSITION_PREFIX + entry.id, 0),
            preferences.getLong(UPDATED_PREFIX + entry.id, 0),
        )
    }

    private fun save(
        name: String,
        entries: List<ShelfEntry>,
    ) {
        val array = JSONArray()
        entries.forEach {
            array.put(
                JSONArray()
                    .put(it.id)
                    .put(it.title)
                    .put(it.artist.orEmpty())
                    .put(it.book)
                    .put(it.count),
            )
        }
        preferences.edit().putString(name, array.toString()).apply()
    }

    @Suppress("MagicNumber")
    private fun read(name: String): List<ShelfEntry> =
        try {
            val array = JSONArray(preferences.getString(name, null) ?: "[]")
            List(array.length()) { index ->
                val row = array.getJSONArray(index)
                ShelfEntry(
                    row.getString(0),
                    row.getString(1),
                    row.getString(2).ifBlank { null },
                    row.getBoolean(3),
                    row.getInt(4),
                )
            }
        } catch (_: JSONException) {
            emptyList()
        }

    companion object {
        private const val HISTORY_LIMIT = 40
    }
}
