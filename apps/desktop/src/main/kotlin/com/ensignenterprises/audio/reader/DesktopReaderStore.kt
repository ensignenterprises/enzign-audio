package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.platform.writePrivateFile
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

internal class DesktopReaderStore(private val directory: Path) : ReaderStorage {
    private val mutex = Mutex()
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val bookAdapter = moshi.adapter(ReaderBook::class.java)
    private val settingsAdapter = moshi.adapter(StoredSettings::class.java)
    private var lastId = 0L
    private val settingsFile get() = directory.resolve("settings.json")

    override suspend fun books(): List<ReaderBook> = readWrite(::listBooks)

    private fun listBooks(): List<ReaderBook> =
        Files.newDirectoryStream(directory, "book-*.json").use { files ->
            files.mapNotNull { decodeBook(it) }
                .sortedWith(compareByDescending<ReaderBook> { it.lastOpened }.thenByDescending { it.id })
        }

    override suspend fun import(name: String, input: InputStream) = readWrite {
        val text = importText(name, input, ::pdfText)
        val books = listBooks()
        if (books.size >= MAX_READER_BOOKS) throw ReaderImportException.LibraryFull()
        val id = maxOf(lastId, books.maxOfOrNull { it.id } ?: 0, System.currentTimeMillis()) + 1
        lastId = id
        writePrivateFile(body(id)) { Files.writeString(it, text) }
        writeBook(ReaderBook(id, readerTitle(name), ReaderPosition(), 0, sizeBytes = Files.size(body(id))))
    }

    override suspend fun document(id: Long): ReaderDocument? = readWrite {
        readBook(id)?.let { ReaderDocument(it, readerChapters(Files.readString(body(id)))) }
    }

    override suspend fun savePosition(id: Long, position: ReaderPosition, opened: Long) = readWrite {
        val book = readBook(id)
        if (book != null && book.lastOpened <= opened) writeBook(book.copy(position = position, lastOpened = opened))
    }

    override suspend fun saveMarks(id: Long, marks: List<EbookMark>) = readWrite {
        val book = readBook(id)
        if (book != null) writeBook(book.copy(marks = marks))
    }

    override suspend fun remove(id: Long) {
        readWrite {
            Files.deleteIfExists(metadata(id))
            Files.deleteIfExists(body(id))
        }
    }

    override suspend fun settings(): ReaderSettings = readWrite {
        val stored = if (Files.exists(settingsFile)) settingsAdapter.fromJson(Files.readString(settingsFile)) else null
        stored?.let { ReaderSettings(it.font, it.points ?: it.size.points, it.dimRead, it.lineGuide, it.brightness, it.layout) } ?: ReaderSettings()
    }

    override suspend fun saveSettings(settings: ReaderSettings) = readWrite {
        val size = ReaderTextSize.nearest(settings.size)
        val stored = StoredSettings(settings.font, size, settings.dimRead, settings.size, settings.lineGuide, settings.brightness, settings.layout)
        writePrivateFile(settingsFile) { Files.writeString(it, settingsAdapter.toJson(stored)) }
    }

    private fun metadata(id: Long) = directory.resolve("book-$id.json")

    private fun body(id: Long) = directory.resolve("book-$id.txt")

    private fun readBook(id: Long): ReaderBook? =
        if (Files.exists(metadata(id))) decodeBook(metadata(id)) else null

    private fun decodeBook(path: Path): ReaderBook? =
        bookAdapter.fromJson(Files.readString(path))?.let { it.copy(position = it.position.fromLocalStorage(), sizeBytes = Files.size(body(it.id))) }

    private fun writeBook(book: ReaderBook) {
        writePrivateFile(metadata(book.id)) { Files.writeString(it, bookAdapter.toJson(book.copy(position = book.position.toLocalStorage()))) }
    }

    private suspend fun <T> readWrite(action: () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            Files.createDirectories(directory)
            action()
        }
    }
}

/** Files from before the size slider have no [points]. */
private data class StoredSettings(
    val font: ReaderFont,
    val size: ReaderTextSize,
    val dimRead: Boolean = true,
    val points: Int? = null,
    val lineGuide: Boolean = false,
    val brightness: Int? = null,
    val layout: ReaderLayout = ReaderLayout.STANDARD,
)
