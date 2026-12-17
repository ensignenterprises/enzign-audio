package com.ensignenterprises.audio.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CancellationException
import java.io.IOException

internal class ReaderLibraryState(
    private val store: ReaderStorage,
) {
    var books by mutableStateOf<List<ReaderBook>?>(null)
        private set
    var settings by mutableStateOf(ReaderSettings())
        private set
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(true)
        private set
    private var hasSettings = false

    suspend fun load() {
        changeLibrary("Couldn’t load the reader library") {
            if (!hasSettings) {
                settings = settings()
                hasSettings = true
            }
        }
    }

    suspend fun loadBook(id: Long): ReaderDocument? =
        runCatching { store.document(id) }
            .onFailure { showFailure(it, "Couldn’t open this book") }
            .getOrNull()

    suspend fun changeLibrary(
        failure: String,
        change: suspend ReaderStorage.() -> Unit,
    ): Boolean {
        busy = true
        return try {
            change(store)
            books = store.books()
            true
        } catch (exception: IOException) {
            showFailure(exception, failure)
            false
        } catch (exception: SecurityException) {
            showFailure(exception, failure)
            false
        } catch (exception: JsonDataException) {
            showFailure(exception, failure)
            false
        } finally {
            busy = false
        }
    }

    suspend fun changeSettings(newSettings: ReaderSettings) {
        settings = newSettings
        runCatching { store.saveSettings(newSettings) }.onFailure { showFailure(it, "Couldn’t save reading settings") }
    }

    suspend fun savePosition(
        id: Long,
        position: ReaderPosition,
        opened: Long,
    ) {
        val existing = books?.firstOrNull { it.id == id }
        if (existing?.lastOpened == opened && existing.position == position) return
        runCatching { store.savePosition(id, position, opened) }
            .onSuccess {
                books = books?.map { if (it.id == id) it.copy(position = position, lastOpened = opened) else it }
            }.onFailure { showFailure(it, "Couldn’t save your place") }
    }

    private fun showFailure(
        exception: Throwable,
        fallback: String,
    ) {
        if (exception is CancellationException) throw exception
        error =
            when (exception) {
                is ReaderImportException.TooLarge -> "Limit: 32 MiB source and 1 MiB of readable text."
                is ReaderImportException.InvalidText -> "Choose UTF-8 text, EPUB or a text-based PDF."
                is ReaderImportException.LibraryFull -> "The shelf is full. Remove a book to import another."
                else -> fallback
            }
    }
}
