package com.ensignenterprises.audio.reader

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

internal fun pdfText(source: ByteArray): String =
    PDDocument.load(source).use { document ->
        require(!document.isEncrypted && document.currentAccessPermission.canExtractContent())
        if (document.numberOfPages > MAX_PDF_PAGES) throw ReaderImportException.TooLarge()
        val output = PdfOutput()
        PDFTextStripper().writeText(document, output)
        output.toString()
    }
