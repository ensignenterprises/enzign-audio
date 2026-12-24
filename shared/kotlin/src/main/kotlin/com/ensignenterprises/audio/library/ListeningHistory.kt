package com.ensignenterprises.audio.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.devicePosition
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class ListeningHistory(
    private val preferences: ShelfPreferences,
) {
    var recent by mutableStateOf(read("recent"))
        private set

    /** Favorites saved on this phone before they moved to the server. */
    val deviceFavorites get() = read("favorites")

    fun forgetDeviceFavorites() {
        preferences.update("favorites" to null)
    }

    /** Replaces the cached recents with the server's list. */
    fun cache(entries: List<ShelfEntry>) {
        recent = entries.take(HISTORY_LIMIT)
        preferences.update("recent" to writeJsonArray(recent) { writer, entry -> writer.shelfEntry(entry) })
    }

    /** Where this phone last was in a book, if anywhere. */
    fun position(bookId: String): BookPosition? = preferences.devicePosition(bookId)

    fun positions(bookIds: List<String>): Map<String, BookPosition> =
        preferences.read {
            buildMap {
                for (id in bookIds) devicePosition(id)?.let { put(id, it) }
            }
        }

    fun observePositions(bookIds: List<String>) = preferences.changes.map { positions(bookIds) }.distinctUntilChanged()

    private fun read(name: String): List<ShelfEntry> =
        readJsonArray(preferences.getString(name, null)) { reader -> reader.nextShelfEntry() }

    companion object {
        const val HISTORY_LIMIT = 40
    }
}
