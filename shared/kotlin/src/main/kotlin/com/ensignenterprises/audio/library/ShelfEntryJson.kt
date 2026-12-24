package com.ensignenterprises.audio.library

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import okio.Buffer
import java.io.IOException

/** Writes a small list as JSON for this device's preferences. */
internal fun <T> writeJsonArray(
    items: List<T>,
    write: (JsonWriter, T) -> Unit,
): String {
    val buffer = Buffer()
    JsonWriter.of(buffer).use { writer ->
        writer.beginArray()
        items.forEach { write(writer, it) }
        writer.endArray()
    }
    return buffer.readUtf8()
}

/** Reads what [writeJsonArray] wrote. Anything unreadable counts as empty. */
internal fun <T> readJsonArray(
    json: String?,
    read: (JsonReader) -> T,
): List<T> =
    try {
        JsonReader.of(Buffer().writeUtf8(json ?: "[]")).use { reader ->
            reader.beginArray()
            buildList {
                while (reader.hasNext()) add(read(reader))
                reader.endArray()
            }
        }
    } catch (_: JsonDataException) {
        emptyList()
    } catch (_: IOException) {
        emptyList()
    }

internal fun JsonWriter.shelfEntry(entry: ShelfEntry) {
    beginArray()
    value(entry.id)
    value(entry.title)
    value(entry.artist.orEmpty())
    value(entry.book)
    value(entry.count.toLong())
    if (entry.song) {
        value(true)
        value(entry.album?.id.orEmpty())
        value(entry.album?.title.orEmpty())
    }
    endArray()
}

/** Earlier versions wrote only the first five values, and skip any others. */
internal fun JsonReader.nextShelfEntry(): ShelfEntry {
    beginArray()
    val entry = ShelfEntry(nextString(), nextString(), nextString().ifBlank { null }, nextBoolean(), nextInt())
    val song = hasNext() && nextBoolean()
    val album = if (song && hasNext()) nextString().ifBlank { null } else null
    val title = if (album != null && hasNext()) nextString() else ""
    while (hasNext()) skipValue()
    endArray()
    return entry.copy(song = song, album = album?.let { ShelfEntry(it, title, entry.artist, book = false) })
}
