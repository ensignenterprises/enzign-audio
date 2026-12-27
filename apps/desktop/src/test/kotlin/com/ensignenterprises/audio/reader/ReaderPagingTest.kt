package com.ensignenterprises.audio.reader

import androidx.compose.ui.graphics.toComposeImageBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turns the pages of the real reader. */
class ReaderPagingTest : ReaderSceneTest() {
    @Test
    fun pageDownMovesThroughTheBookAndPageUpComesBack() {
        settle()
        assertEquals(0, place.chapter)
        val places = mutableListOf(place)
        while (places.size < 60) {
            page(forward = true)
            if (place == places.last()) break
            places += place
        }
        assertEquals("every chapter is read", listOf(0, 1, 2), places.map { it.chapter }.distinct())
        assertTrue("each turn moves forward", places.zipWithNext().all { (a, b) -> b.isAfter(a) })
        assertTrue("chapters take several pages", places.count { it.chapter == 1 } > 3)
        repeat(places.size + 5) { page(forward = false) }
        assertEquals(ReaderPosition(0, 0, 0, 0), place)
    }

    @Test
    fun pageUpFromAChapterStartShowsTheEndOfTheOneBefore() {
        settle()
        while (place.chapter == 0) page(forward = true)
        page(forward = false)
        assertEquals(0, place.chapter)
        assertTrue("lands near the end, not at the start", place.item > 8)
    }

    @Test
    fun quickTurnsAreNotLost() {
        settle()
        repeat(3) { page(forward = true) }
        val slow = place
        repeat(6) { page(forward = false) }
        onUi { repeat(3) { turn(true) } }
        settle()
        assertEquals(slow, place)
    }

    @Test
    fun turningPagesLeavesTheVoiceWhereItIs() {
        settle()
        val spoken = book.words.position(0, 2, 1)
        onUi {
            narration.voice = "Offline"
            narration.start(book, spoken, persist = {})
        }
        settle()
        val started = narration.latestSeek
        repeat(12) { page(forward = true) }
        assertTrue(narration.playing)
        assertSame("nothing moved the voice", started, narration.latestSeek)
        assertEquals(0, narration.position?.chapter)
    }

    @Test
    fun changingTheTextSizeKeepsThePlace() {
        settle()
        repeat(3) { page(forward = true) }
        val before = place
        (14..48).forEach { size ->
            onUi { settings.value = settings.value.copy(size = size) }
            settle(3)
        }
        settle()
        assertEquals(before, place)
        page(forward = true)
        assertTrue("$place is after $before", place.isAfter(before))
        assertEquals(before.chapter, place.chapter)
        assertTrue("one large page is short: $place after $before", place.item - before.item <= 1)
    }

    @Test
    fun changingTheTextSizeShowsTheSamePageAgain() {
        settle()
        repeat(3) { page(forward = true) }
        assertResizingComesBack()
    }

    @Test
    fun changingTheTextSizeWhileTheVoiceReadsElsewhereKeepsThePage() {
        settle()
        onUi {
            narration.voice = "Offline"
            narration.start(book, book.words.position(0, 1), persist = {})
        }
        settle()
        repeat(2) { page(forward = true) }
        assertResizingComesBack()
    }

    private fun assertResizingComesBack() {
        fun resize(size: Int) {
            onUi { settings.value = settings.value.copy(size = size) }
            settle()
        }
        // The first change lines the top word up with the top of the screen.
        listOf(21, 20).forEach(::resize)
        val before = pixels()
        listOf(48, 14, 20).forEach(::resize)
        assertTrue("shows the same text", before.contentEquals(pixels()))
    }

    @Test
    fun theSliderSavesTheSizeItShows() {
        settle()
        click(328f, 26f)
        click(300f, 503f)
        assertTrue("${settings.value.size}", settings.value.size in 40..46)
        click(60f, 503f)
        assertTrue("${settings.value.size}", settings.value.size in 14..17)
    }

    @Test
    fun chaptersPastTheEdgeOfTheBookDoNotExist() {
        assertNull(book.pastChapter(0, forward = false))
        assertNull(book.pastChapter(2, forward = true))
        assertEquals(book.words.position(2, 0), book.pastChapter(1, forward = true))
        assertEquals(12, book.pastChapter(1, forward = false)?.item)
    }

    /** The text on screen, without the controls around it. */
    private fun pixels(): IntArray = onUi {
        val image = scene.render(frame++ * 16_000_000L).use { it.toComposeImageBitmap() }
        IntArray(400 * 400).also { image.readPixels(it, startY = 200, width = 400, height = 400) }
    }
}
