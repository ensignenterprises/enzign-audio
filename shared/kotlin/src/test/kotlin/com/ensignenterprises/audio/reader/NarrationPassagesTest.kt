@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationPassagesTest {
    @Test
    fun printedLinesBecomeParagraphs() {
        val book = index(
            "It was a cold morning and the bell rang over the whole",
            "town while Mary walked to the station with her two",
            "brothers. She had not slept.",
            "“Is it late?” she asked them, and nobody answered her at",
            "all.",
        )
        val passages = passages(book)
        assertEquals(
            listOf(
                "Chapter One",
                "It was a cold morning and the bell rang over the whole town while Mary walked to the station with her two " +
                    "brothers. She had not slept.",
                "“Is it late?” she asked them, and nobody answered her at all.",
            ),
            passages.map(NarrationPassage::text),
        )
        assertEquals(listOf(true, false, true), passages.map(NarrationPassage::endsSection))
        val town = passages[1].place(passages[1].text.indexOf("Mary"))
        assertEquals(2, town.block.position.item)
        assertEquals(11, town.character)
    }

    @Test
    fun wordsAndSentencesContinueOverALineOrPageBreak() {
        val book = index(
            "It was a cold morning and the bell rang over the beau-",
            "tiful town while Mary walked along the road and over the",
            "",
            "12",
            "",
            "bridge to the old station by the river, where she waited",
            "for the train.",
        )
        assertEquals(
            "It was a cold morning and the bell rang over the beautiful town while Mary walked along the road and over the " +
                "bridge to the old station by the river, where she waited for the train.",
            passages(book)[1].text,
        )
    }

    @Test
    fun paragraphsHeadingsAndListsStayApart() {
        val paragraph = "It was a cold morning and the bell rang over the whole town while Mary walked to the station. ".repeat(4).trim()
        val epub = listOf("A New Day", paragraph, "“No,” she said.", paragraph, "Apples", "Pears", "1. First things first")
        assertEquals(epub, passages(index(*epub.toTypedArray())).drop(1).map(NarrationPassage::text))
    }

    @Test
    fun aParagraphThatTheImporterDividedIsReadAsOne() {
        val text = "The bell rang over the town and nobody came to look for it at all ".repeat(20).trim() + "."
        val chapter = readerChapters("Chapter 1\n$text").single()
        assertTrue(chapter.blocks.size > 1)
        assertEquals(text, passages(ReaderWordIndex(listOf(chapter)))[1].text)
    }

    @Test
    fun systemVoicesGetLongPassagesInPartsThatEndWithASentence() {
        val sentence = "The bell rang over the town and nobody came to look for it at all. "
        val text = sentence.repeat(100).trim()
        val parts = speechParts(text, 4).map(text::substring)
        assertEquals(text.substring(4), parts.joinToString(""))
        assertTrue(parts.size > 3 && parts.all { it.length <= 2000 && it.trimEnd().endsWith(".") })
        assertEquals(listOf(2000, 2000, 1000), speechParts("a".repeat(5000), 0).map { it.count() })
    }

    @Test
    fun aFileWithoutPunctuationIsNotOnePassage() {
        val lines = Array(1000) { "the bell rang over the town and nobody came to look for it" }
        assertTrue(passages(index(*lines)).size > 2)
    }

    @Test
    fun skippingGoesToTheNextSentenceAndNotTheNextLine() {
        val book = index(
            "It was a cold morning and the bell rang over the whole",
            "town while Mary walked. She had not slept since the",
            "storm, and it was late.",
            "Then the train came.",
        )
        val slept = book.skipSentence(book.position(0, 1), forward = true)
        assertEquals(book.position(0, 2, 4), slept)
        assertEquals(book.position(0, 4), book.skipSentence(slept, forward = true))
        assertEquals(slept, book.skipSentence(book.position(0, 3, 2), forward = false))
        assertEquals(book.position(0, 1), book.skipSentence(slept, forward = false))
    }

    @Test
    fun readingContinuesFromAPlaceInsideAPassage() {
        val passage = passages(index("The bell rang over the town and all of", "the people came out to see it."))[1]
        val rest = passage.from(passage.place(passage.text.indexOf("came")))
        assertEquals("the people came out to see it.", rest.text)
        assertEquals("came", rest.text.substring(rest.words[rest.startWord]))
    }

    @Test
    fun systemVoicesHearWholeParagraphsAndReportBookPlaces() = kotlinx.coroutines.runBlocking {
        val spoken = mutableListOf<String>()
        val narrator = object : Narrator {
            override suspend fun voices() = listOf("System")
            override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
                spoken += text
                onWord(0)
                onWord(text.indexOf("people").coerceAtLeast(0))
            }
            override fun close() = Unit
        }
        val book = index("The bell rang over the town and all of", "the people came out to see it.")
        val heard = mutableListOf<Pair<Int, Int>>()
        val entered = mutableListOf<Int>()
        narrator.speakBlocks("System", blocks(book), 1f, { entered.add(it.position.item) }) { block, at ->
            heard += block.position.item to at
        }
        assertEquals(listOf("Chapter One", "The bell rang over the town and all of the people came out to see it."), spoken)
        assertEquals(listOf(0, 1, 2), entered)
        assertEquals(2 to 4, heard.last())
    }

    private fun index(vararg blocks: String) = ReaderWordIndex(listOf(ReaderChapter("Chapter One", blocks.toList())))

    private fun blocks(book: ReaderWordIndex) = generateSequence(ReaderPosition(), book::nextNarrationBlock)
        .map { NarrationBlock(it, book.text(it.chapter, it.item), book.lineWidth(it.chapter)) }

    private fun passages(book: ReaderWordIndex) = narrationPassages(blocks(book)).toList()
}
