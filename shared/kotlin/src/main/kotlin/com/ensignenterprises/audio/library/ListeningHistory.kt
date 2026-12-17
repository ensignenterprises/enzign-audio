package com.ensignenterprises.audio.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.devicePosition
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import okio.Buffer
import java.io.IOException

internal class ListeningHistory(
    private val preferences: ShelfPreferences,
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
        preferences.update("favorites" to null)
    }

    /** Replaces the cached recents with the server's list. */
    fun cache(entries: List<ShelfEntry>) {
        recent = entries.take(HISTORY_LIMIT)
        save("recent", recent)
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

    private fun save(
        name: String,
        entries: List<ShelfEntry>,
    ) {
        val buffer = Buffer()
        JsonWriter.of(buffer).use { writer ->
            writer.beginArray()
            entries.forEach { entry ->
                writer
                    .beginArray()
                    .value(entry.id)
                    .value(entry.title)
                    .value(entry.artist.orEmpty())
                    .value(entry.book)
                    .value(entry.count.toLong())
                    .endArray()
            }
            writer.endArray()
        }
        preferences.update(name to buffer.readUtf8())
    }

    private fun read(name: String): List<ShelfEntry> =
        try {
            val buffer = Buffer().writeUtf8(preferences.getString(name, null) ?: "[]")
            JsonReader.of(buffer).use { reader ->
                reader.beginArray()
                buildList {
                    while (reader.hasNext()) {
                        reader.beginArray()
                        add(
                            ShelfEntry(
                                reader.nextString(),
                                reader.nextString(),
                                reader.nextString().ifBlank { null },
                                reader.nextBoolean(),
                                reader.nextInt(),
                            ),
                        )
                        while (reader.hasNext()) reader.skipValue()
                        reader.endArray()
                    }
                    reader.endArray()
                }
            }
        } catch (_: JsonDataException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }

    companion object {
        private const val HISTORY_LIMIT = 40
    }
}
