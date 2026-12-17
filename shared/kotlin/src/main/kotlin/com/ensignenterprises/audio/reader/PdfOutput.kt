package com.ensignenterprises.audio.reader

import java.io.Writer

/** Stop extraction before a PDF with repeated page contents fills the heap. */
internal class PdfOutput : Writer() {
    private val result = StringBuilder()

    override fun write(
        buffer: CharArray,
        offset: Int,
        count: Int,
    ) {
        if (count > MAX_BOOK_BYTES - result.length) throw ReaderImportException.TooLarge()
        result.append(buffer, offset, count)
    }

    override fun flush() = Unit

    override fun close() = Unit

    override fun toString(): String = result.toString()
}

internal const val MAX_PDF_PAGES = 4096
