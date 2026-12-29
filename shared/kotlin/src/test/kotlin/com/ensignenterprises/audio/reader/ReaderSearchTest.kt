package com.ensignenterprises.audio.reader

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderSearchTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val text =
        """
        Chapter 1
        There were ninety-two steps to the lamp
        room, and Mara didn’t count them.

          “Leave the CAFÉ open,” she said to the keeper.
        Chapter 2
        The lamp room was dark. An old bell was lying in the sand by the lighthouse.
        """.trimIndent()
    private val chapters = readerChapters(text)
    private val words = ReaderWordIndex(chapters)
    private val search = readerSearch(chapters, words)

    private fun matches(query: String) =
        search.find(query).finds.map {
            val snippet = words.snippet(it)
            snippet.text.substring(snippet.match)
        }

    @Test
    fun aPhraseIsFoundAcrossALineBreakInEveryChapter() {
        val found = search.find("lamp room")
        assertTrue(found.exact)
        assertEquals(listOf(0, 1), found.finds.map { words.positionOf(it.word).chapter })
        assertEquals(listOf("lamp room", "lamp room"), matches("lamp room"))
        assertEquals(
            "…were ninety-two steps to the lamp room, and Mara didn’t count them. “Leave the CAFÉ open,” she said to the keeper.",
            words.snippet(found.finds[0]).text,
        )
        assertTrue(words.snippet(found.finds[1]).text.startsWith("The lamp room was dark."))
    }

    @Test
    fun capitalsAccentsAndPunctuationDoNotMatter() {
        assertEquals(listOf("didn’t count them. “Leave the CAFÉ"), matches("DIDN'T count them leave the cafe"))
        assertEquals(listOf("didn’t"), matches("didnt"))
        assertEquals(listOf("ninety-two"), matches("ninety two"))
    }

    @Test
    fun theLastWordCanBeHalfTyped() {
        assertEquals(listOf("the lighthouse"), matches("the ligh"))
        assertEquals("only the last word", emptyList<String>(), matches("lig house"))
        assertEquals("inside a word when nothing starts with it", listOf("lighthouse"), matches("house"))
    }

    @Test
    fun aPhraseRememberedWrongFindsTheClosestPassage() {
        val found = search.find("an old bell buried in the sand")
        assertFalse(found.exact)
        assertEquals("An old bell was lying in the sand", matches("an old bell buried in the sand").first())
        assertTrue(search.find("purple elephants dancing").finds.isEmpty())
    }

    @Test
    fun onlyTheLastWordTypedMatchesLongerWords() {
        // "light" isn't the last word, so "lighthouse" doesn't count for it.
        assertEquals(emptyList<String>(), matches("the light the"))
        assertEquals(listOf("sand by the lighthouse"), matches("sand the light"))
    }

    @Test
    fun theSearchSurvivesARotation() =
        runBlocking {
            val document = ReaderDocument(ReaderBook(1, "Synthetic", ReaderPosition(), 0), chapters)
            val before = ReaderSearching(document)
            before.query = "lamp room"
            assertFalse("nothing to open yet", before.current)
            before.search()
            assertTrue(before.current)
            before.shown = before.finds?.finds?.last()
            val saver = ReaderSearching.saver(document)
            val saved = with(saver) { SaverScope { true }.save(before) }
            val after = saver.restore(saved!!)!!
            assertEquals(before.query to before.shown, after.query to after.shown)
            after.search()
            assertEquals(before.finds, after.finds)
            after.query = "lamp roo"
            assertFalse("the old results can't be opened", after.current)
        }

    @Test
    fun nothingRunsFromOneChapterIntoTheNext() {
        assertFalse(search.find("keeper chapter 2").exact)
        assertEquals(listOf("Chapter 2"), matches("chapter 2"))
    }

    @Test
    fun emptyAndOddQueriesFindNothing() {
        listOf("", "  ", "?!", "\u0301").forEach { assertTrue(it, search.find(it).finds.isEmpty()) }
        assertTrue(readerSearch(emptyList(), ReaderWordIndex(emptyList())).find("lamp").finds.isEmpty())
    }

    @Test
    fun aSearchReadBackFromItsFileFindsTheSame() {
        val file = folder.root.resolve("deep/book.words")
        file.replaceWith(search.bytes())
        assertEquals(words.total, ReaderSearch.wordCount(file))
        val again = ReaderSearch.read(file)!!
        listOf("lamp room", "cafe", "an old bell buried in the sand", "purple elephants").forEach {
            assertEquals(search.find(it), again.find(it))
        }
        assertEquals(listOf("book.words"), file.parentFile.list()!!.toList())
        // One that wasn't written to the end is as good as none.
        file.writeBytes(file.readBytes().dropLast(1).toByteArray())
        assertEquals(null, ReaderSearch.read(file))
        assertEquals(null, ReaderSearch.wordCount(folder.root.resolve("missing.words")))
    }

    @Test
    fun aBookWithoutTextIsRememberedAsOne() {
        val file = folder.root.resolve("scan.words")
        file.replaceWith(readerSearch(emptyList(), ReaderWordIndex(emptyList())).bytes())
        assertEquals(0, ReaderSearch.wordCount(file))
        assertTrue(ReaderSearch.read(file)!!.find("lamp").finds.isEmpty())
    }

    @Test
    fun titlesMatchByWholeWordsUpToTheLast() {
        assertTrue(titleHas("The Quiet Harbor", "quiet har"))
        assertTrue(titleHas("Vol. 07 — Café Tales", "cafe tales"))
        assertFalse(titleHas("The Quiet Harbor", "qui harbor"))
        assertFalse(titleHas("The Quiet Harbor", " ?"))
    }

    @Test
    fun theFoundWordsAreMarkedInEachParagraphTheyTouch() {
        val find = search.find("lamp room").finds.first()
        assertEquals(7..7, words.wordsOf(find.words, 0, 1))
        assertEquals(0..0, words.wordsOf(find.words, 0, 2))
        assertEquals(null, words.wordsOf(find.words, 0, 4))
    }
}
