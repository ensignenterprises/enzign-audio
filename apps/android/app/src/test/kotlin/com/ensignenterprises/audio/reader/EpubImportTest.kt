package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubImportTest {
    @Test
    fun androidReaderExtractsParagraphsWithoutOptionalRegexEngine() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun entry(
                path: String,
                xml: String,
            ) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfile full-path="book.opf"/></container>""")
            entry(
                "book.opf",
                """<package><manifest><item id="p" href="page.xhtml"/></manifest>
                    <spine><itemref idref="p"/></spine></package>""",
            )
            entry("page.xhtml", "<body><p>One &amp; two</p><p>Three</p></body>")
        }
        val text = importText("story.epub", bytes.toByteArray().inputStream()) { error("Unexpected PDF") }
        assertEquals("One & two\nThree", text)
    }
}
