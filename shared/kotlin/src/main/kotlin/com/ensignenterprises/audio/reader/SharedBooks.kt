package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * The books a server shares. The text of each stays on this device once it was
 * needed, in the server's cache [folder], which goes when the server is removed.
 */
internal class SharedBooks(
    connect: () -> EbooksApi,
    private val folder: File,
    /** Whether this connection costs money and nobody allowed that. */
    val waitsForWifi: () -> Boolean = { false },
) {
    val api: EbooksApi by lazy(connect)
    private var closed = false

    /** Saves a file unless the server was removed meanwhile, when nothing may be left of it. */
    @Synchronized
    fun keep(
        file: File,
        bytes: ByteArray,
    ) {
        if (!closed) file.replaceWith(bytes)
    }

    @Synchronized
    fun close() {
        closed = true
    }

    /** Every book, not only a page of them. What is kept of books that are gone goes too. */
    suspend fun all(): List<Ebook> {
        val books = mutableListOf<Ebook>()
        do {
            val page = api.listEbooks(books.size, PAGE)
            books += page.items
        } while (page.nextOffset != null && page.items.isNotEmpty())
        withContext(Dispatchers.IO) { folder.keepOnly(books.flatMap { listOf(text(it), index(it)) }) }
        return books
    }

    /** The ID comes from the server, so it is made safe for a file name. */
    private fun file(
        book: Ebook,
        kind: String,
    ) = File(folder, URLEncoder.encode(book.id, "UTF-8") + kind)

    private fun text(book: Ebook) = file(book, ".txt")

    /** Where the search of a book is kept. */
    fun index(book: Ebook): File = file(book, ".words")

    fun has(book: Ebook): Boolean = text(book).isFile

    suspend fun read(book: Ebook): String =
        withContext(Dispatchers.IO) {
            val kept = text(book)
            try {
                kept.readText()
            } catch (_: IOException) {
                val text = api.download(book)
                // Without room for it the book still opens.
                runCatching { keep(kept, text.toByteArray()) }
                text
            }
        }

    private companion object {
        const val PAGE = 100
    }
}

internal suspend fun EbooksApi.download(book: Ebook): String =
    withContext(Dispatchers.IO) {
        if (book.sizeBytes > MAX_SOURCE) throw ReaderImportException.TooLarge()
        getEbookContent(book.id).use { importText("book." + book.format.value, it.byteStream(), ::pdfText) }
    }

internal fun File.keepOnly(files: List<File>) {
    val kept = files.toSet()
    listFiles().orEmpty().filter { it !in kept }.forEach(File::delete)
}
