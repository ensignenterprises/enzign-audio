package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.EbookMark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookImportTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun readsSpineOrderWithoutScriptsAndKeepsLocalMarks() = runBlocking {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun entry(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfile full-path="OEBPS/book.opf"/></container>""")
            entry("OEBPS/book.opf", """<package><manifest>
                <item id="a" href="a.xhtml"/><item id="b" href="b%20c.xhtml"/>
                </manifest><spine><itemref idref="b"/><itemref idref="a"/></spine></package>""")
            entry("OEBPS/a.xhtml", "<p>End.</p><script>ignored</script>")
            entry("OEBPS/b c.xhtml", "<p>Start &amp;\nmiddle.</p>")
        }
        val dir = folder.root.toPath()
        val store = DesktopReaderStore(dir)
        store.import("Novel.EPUB", bytes.toByteArray().inputStream())
        val book = store.books().single()
        assertEquals("Novel", book.title)
        val marks = listOf(EbookMark(0, 1, "My note"))
        store.saveMarks(book.id, marks)
        store.savePosition(book.id, ReaderPosition(item = 1), 100)
        val doc = checkNotNull(DesktopReaderStore(dir).document(book.id))
        assertEquals(marks, doc.book.marks)
        assertEquals(listOf("Start & middle.", "End."), doc.chapters.single().blocks.filterNot { it.isBlank() })
    }

    @Test
    fun extractsPdfTextAndRejectsInvalidOrOversizedInput() {
        val bytes = ByteArrayOutputStream()
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use {
                it.beginText()
                it.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f)
                it.newLineAtOffset(30f, 300f)
                it.showText("Synthetic PDF")
                it.endText()
            }
            document.save(bytes)
        }
        assertTrue(importText("book.pdf", bytes.toByteArray().inputStream(), ::pdfText).contains("Synthetic PDF"))
        assertThrows(ReaderImportException.InvalidText::class.java) {
            importText("broken.epub", "invalid".byteInputStream(), ::pdfText)
        }
        assertThrows(ReaderImportException.TooLarge::class.java) { "abc".byteInputStream().boundedBytes(2) }
    }

    @Test
    fun capsExtractedCharactersDuringPdfParsing() {
        val output = PdfOutput()
        output.write(CharArray(MAX_BOOK_BYTES))
        assertThrows(ReaderImportException.TooLarge::class.java) { output.write("x") }
    }

    @Test
    fun narrationStartsAtSavedWordAndKeepsSavingThroughChapterChanges() = runBlocking {
        val document = ReaderDocument(
            ReaderBook(1, "Story", ReaderPosition(), 0),
            readerChapters("Chapter 1\nSkip\nSkip Start now.\n\nChapter 2\nEnd"),
        )
        val heard = mutableListOf<String>()
        val saved = CompletableDeferred<ReaderPosition>()
        val positions = mutableListOf<ReaderPosition>()
        lateinit var narration: ReaderNarration
        val engine = object : Narrator {
            override suspend fun voices() = listOf("Offline")
            override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
                assertEquals("Offline", voice)
                if (text == "Start now.") {
                    onWord(6)
                    assertEquals(2, narration.position?.offset)
                }
                heard.add(text)
            }
            override fun close() = Unit
        }
        narration = ReaderNarration(this, { engine })
        narration.voice = "Offline"
        narration.start(document, document.words.position(0, 2, 1), playback = null, persist = {
            positions.add(it)
            if (it.percent == 100) saved.complete(it)
        })
        val finished = withTimeout(2000) { saved.await() }
        assertEquals(listOf("Start now.", "Chapter 2", "End"), heard)
        assertEquals(document.words.position(1, 0), positions.first())
        assertEquals(ReaderPosition(1, 1, percent = 100), finished)
        narration.close()
    }

    @Test
    fun savesSpokenWordWhenAnotherPlayerTakesOver() = runBlocking {
        val book = ReaderBook(1, "Story", ReaderPosition(), 0)
        val document = ReaderDocument(book, readerChapters("First second third"))
        val speaking = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<ReaderPosition>()
        val engine = object : Narrator {
            override suspend fun voices() = listOf("Offline")
            override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
                onWord(6)
                speaking.complete(Unit)
                awaitCancellation()
            }
            override fun close() = Unit
        }
        val narration = ReaderNarration(this, { engine })
        narration.voice = "Offline"
        val initial = document.words.position(0, 1)
        narration.start(document, initial, playback = null, persist = { saved.complete(it) })
        withTimeout(2000) { speaking.await() }
        narration.stop()
        val expected = document.words.position(0, 1, 1)
        assertEquals(expected, narration.spotFor(document))
        assertEquals(expected, withTimeout(2000) { saved.await() })
        narration.close()
    }

    @Test
    fun waitsForCancelledSpeechBeforeReadingFromNewWord() = runBlocking {
        val book = ReaderBook(1, "Story", ReaderPosition(), 0)
        val document = ReaderDocument(book, readerChapters("First second third"))
        val began = CompletableDeferred<Unit>()
        val finishCancellation = CompletableDeferred<Unit>()
        val spoken = CompletableDeferred<String>()
        var cancelled = false
        val engine = object : Narrator {
            override suspend fun voices() = listOf("Offline")
            override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
                if (text == "First second third") {
                    try {
                        began.complete(Unit)
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            finishCancellation.await()
                            cancelled = true
                        }
                    }
                } else {
                    assertTrue(cancelled)
                    spoken.complete(text)
                }
            }
            override fun close() = Unit
        }
        val narrator = ReaderNarration(this, { engine })
        narrator.voice = "Offline"
        narrator.start(document, document.words.position(0, 1), playback = null, persist = {})
        withTimeout(2000) { began.await() }
        try {
            narrator.start(document, document.words.position(0, 1, 1), playback = null, persist = {})
            yield()
            assertTrue(!spoken.isCompleted)
        } finally {
            finishCancellation.complete(Unit)
        }
        assertEquals("second third", withTimeout(2000) { spoken.await() })
        narrator.close()
    }

}
