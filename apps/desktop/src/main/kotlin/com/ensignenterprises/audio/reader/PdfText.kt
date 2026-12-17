package com.ensignenterprises.audio.reader

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

internal fun pdfText(source: ByteArray): String =
    Loader.loadPDF(source).use { document ->
        require(!document.isEncrypted && document.currentAccessPermission.canExtractContent())
        if (document.numberOfPages > MAX_PDF_PAGES) throw ReaderImportException.TooLarge()
        val output = PdfOutput()
        PDFTextStripper().writeText(document, output)
        output.toString()
    }
