package com.ensignenterprises.audio.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DesktopReaderStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun reopensImportedTextAndKeepsNewerReadingPosition() = runBlocking {
        val directory = folder.root.toPath().resolve("reader")
        val source = folder.newFile("Fixture.txt").apply { writeText("Chapter 1\nA synthetic book.\n\nChapter 2\nThe end.") }
        val position = ReaderPosition(chapter = 1, item = 1, offset = 1, percent = 60)
        val settings = ReaderSettings(ReaderFont.SANS_SERIF, 37)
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

    @Test
    fun keepsTheSizeChosenBeforeTheSliderAndStaysReadableForOlderVersions() = runBlocking {
        val file = folder.root.toPath().resolve("settings.json")
        file.writeText("""{"font":"SERIF","size":"EXTRA_LARGE","dimRead":false}""")
        val store = DesktopReaderStore(folder.root.toPath())
        assertEquals(ReaderSettings(ReaderFont.SERIF, 30, dimRead = false), store.settings())
        store.saveSettings(ReaderSettings(size = 48))
        assertTrue(file.readText().contains(""""size":"EXTRA_LARGE""""))
        assertEquals(48, store.settings().size)
        assertNull("left to the device until it is chosen", store.settings().brightness)
        store.saveSettings(ReaderSettings(brightness = 40))
        assertEquals(40, store.settings().brightness)
        assertEquals(ReaderLayout.STANDARD, store.settings().layout)
        store.saveSettings(ReaderSettings(layout = ReaderLayout.LEFT))
        assertEquals(ReaderLayout.LEFT, store.settings().layout)
    }
}
