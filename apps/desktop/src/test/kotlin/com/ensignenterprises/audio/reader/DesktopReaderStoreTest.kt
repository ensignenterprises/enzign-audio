package com.ensignenterprises.audio.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopReaderStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun reopensImportedTextAndKeepsNewerReadingPosition() = runBlocking {
        val directory = folder.root.toPath().resolve("reader")
        val source = folder.newFile("Fixture.txt").apply { writeText("Chapter 1\nA synthetic book.\n\nChapter 2\nThe end.") }
        val position = ReaderPosition(chapter = 1, item = 1, offset = 1, percent = 60)
        val settings = ReaderSettings(ReaderFont.SANS_SERIF, ReaderTextSize.LARGE)
        val first = DesktopReaderStore(directory)
        source.inputStream().use { first.import(source.name, it) }
        val book = first.books().single()
        first.savePosition(book.id, position, opened = 1000)
        first.saveSettings(settings)

        val reopened = DesktopReaderStore(directory)
        reopened.savePosition(book.id, ReaderPosition(), opened = 900)
        val document = requireNotNull(reopened.document(book.id))
        assertEquals("Fixture", document.book.title)
        assertEquals(position, document.book.position)
        assertEquals(listOf("Chapter 1", "Chapter 2"), document.chapters.map { it.title })
        assertEquals(settings, reopened.settings())
        reopened.remove(book.id)
        assertNull(reopened.document(book.id))
        assertFalse(source.readText().isEmpty())
    }
}
