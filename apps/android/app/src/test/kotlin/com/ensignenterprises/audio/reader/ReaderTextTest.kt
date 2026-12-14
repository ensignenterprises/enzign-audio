package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextTest {
    @Test
    fun acceptsUtf8WithBomAndRejectsInvalidOrEmptyDocuments() {
        assertEquals("Résumé\r\n水", readBookText("\uFEFFRésumé\r\n水".byteInputStream()))
        assertThrows(ReaderImportException.InvalidText::class.java) {
            readBookText(byteArrayOf(0xC3.toByte(), 0x28).inputStream())
        }
        assertThrows(ReaderImportException.InvalidText::class.java) { readBookText("  \n ".byteInputStream()) }
        assertThrows(ReaderImportException.InvalidText::class.java) { readBookText("ab\u0000cd".byteInputStream()) }
    }

    @Test
    fun acceptsTheByteLimitAndRejectsAnythingLarger() {
        val text = ByteArray(MAX_BOOK_BYTES) { 'a'.code.toByte() }
        assertEquals(MAX_BOOK_BYTES, readBookText(text.inputStream()).length)
        assertThrows(ReaderImportException.TooLarge::class.java) {
            readBookText((text + 'a'.code.toByte()).inputStream())
        }
    }

    @Test
    fun extractsChapterHeadingsAndRetainsTheOpeningText() {
        val text = "Preface\r\n\r\n# Chapter I: The shore\r\nA wave.\r\n\r\nChapter 2 — The hill\r\nThe path."
        val chapters = readerChapters(text)
        assertEquals(listOf("Beginning", "Chapter I: The shore", "Chapter 2 — The hill"), chapters.map { it.title })
        assertEquals(listOf("Preface"), chapters[0].blocks)
        assertEquals(listOf("A wave."), chapters[1].blocks)
        assertEquals(listOf("The path."), chapters[2].blocks)
    }

    @Test
    fun splitsAPlainTextBookWithoutLosingCharactersOrSplittingSurrogates() {
        val text = "あ".repeat(959) + "🌲" + "é".repeat(1_400)
        val chapter = readerChapters(text).single()
        assertEquals("Beginning", chapter.title)
        assertEquals(text, chapter.blocks.joinToString(""))
        assertTrue(chapter.blocks.size > 1)
        assertFalse(chapter.blocks.any { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
    }

    @Test
    fun computesProgressAcrossChapterHeadingAndTextBlocks() {
        val book = ReaderBook(1, "Fiction", ReaderPosition(), 0)
        val document = ReaderDocument(book, readerChapters("Chapter 1\nOne\nTwo\nChapter 2\nThree"))
        assertEquals(0, document.percentage(0, 0))
        assertEquals(40, document.percentage(0, 2))
        assertEquals(60, document.percentage(1, 0))
        assertEquals(80, document.percentage(1, 1))
    }

    @Test
    fun groupsNumberedVolumesInNumericOrderAndKeepsStandaloneBooks() {
        val titles = listOf("Fiction Vol. 10", "Solo", "fiction - Volume 2", "Another story")
        val books = titles.mapIndexed { index, title -> ReaderBook(index.toLong(), title, ReaderPosition(), 0) }
        val shelves = readerShelves(books)
        assertEquals(listOf("Bookshelf", "Fiction"), shelves.map { it.title })
        assertEquals(listOf("Another story", "Solo"), shelves.first().books.map { it.book.title })
        assertEquals(listOf(2, 10), shelves.last().books.map { it.volume })
        assertEquals("Fiction", readerTitle("  Fiction.TXT  "))
    }

    @Test
    fun selectingTheVisibleChapterPreservesTheBookmark() {
        val position = ReaderPosition(0, 1, 25, 12)
        val chapter = ReaderChapter("One", listOf("First", "Second"))
        val document = ReaderDocument(ReaderBook(1, "Example", position, 0), listOf(chapter))
        assertEquals(position, document.selectChapter(position, 0))
    }
}
