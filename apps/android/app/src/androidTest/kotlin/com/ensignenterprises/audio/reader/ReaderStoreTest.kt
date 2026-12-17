package com.ensignenterprises.audio.reader

import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.EbookMark
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderStoreTest {
    @get:Rule
    val directory = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir)

    @Test
    fun privatelyStoresTextSettingsAndProgressAcrossReopenAndDeletesTheCopy() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = ReaderStore(context, directory.root)
            val source = "Chapter 1\nMorning.\nChapter 2\nNight.".toByteArray()
            source.inputStream().use { store.import("Story.txt", it) }
            val id = store.books().single().id
            val position = ReaderPosition(chapter = 1, item = 1, offset = 3, percent = 75)
            val settings = ReaderSettings(ReaderFont.SANS_SERIF, ReaderTextSize.LARGE)
            store.savePosition(id, position, opened = 1234)
            store.saveSettings(settings)
            val marks = listOf(EbookMark(1, 1, "Synthetic note"))
            store.saveMarks(id, marks)

            val reopened = ReaderStore(context, directory.root)
            val book = reopened.books().single()
            val document = checkNotNull(reopened.document(id))
            assertEquals("Story", book.title)
            assertEquals(1234L, book.lastOpened)
            assertEquals(position, book.position)
            assertEquals(marks, document.book.marks)
            assertEquals(listOf("Night."), document.chapters[1].blocks)
            assertEquals(settings, reopened.settings())

            reopened.remove(id)
            reopened.savePosition(id, position, opened = 5678)
            assertNull(reopened.document(id))
            assertEquals(emptyList<ReaderBook>(), reopened.books())
            assertEquals("Chapter 1\nMorning.\nChapter 2\nNight.", source.decodeToString())
        }

    @Test
    fun storesAndLoadsABookAtTheByteLimit() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = ReaderStore(context, directory.root)
            val text = "a".repeat(MAX_BOOK_BYTES)
            text.byteInputStream().use { store.import("Long book.txt", it) }
            val document = checkNotNull(store.document(store.books().single().id))
            assertEquals(
                text,
                document.chapters
                    .single()
                    .blocks
                    .joinToString(""),
            )
        }
}
