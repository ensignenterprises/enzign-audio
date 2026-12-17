package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class SharedReading(
    private val api: EbooksApi,
    private val id: String,
    private var current: EbookReading,
    val document: ReaderDocument,
) {
    private val lock = Mutex()
    private var pending = current

    suspend fun save(change: (EbookReading) -> EbookReading) {
        lock.withLock {
            pending = change(pending)
            if (pending != current) {
                current = api.saveEbookReading(id, pending)
                pending = current
            }
        }
    }
}

internal suspend fun EbooksApi.openShared(book: Ebook): SharedReading =
    withContext(Dispatchers.IO) {
        if (book.sizeBytes > MAX_SOURCE) throw ReaderImportException.TooLarge()
        val state = getEbookReading(book.id)
        val text =
            getEbookContent(book.id).use { body ->
                importText("book." + book.format.value, body.byteStream(), ::pdfText)
            }
        val position = ReaderPosition(state.chapter, state.item, 0, state.percent)
        val metadata = ReaderBook(-1, book.title, position, 0, state.marks)
        SharedReading(this@openShared, book.id, state, ReaderDocument(metadata, readerChapters(text)))
    }
