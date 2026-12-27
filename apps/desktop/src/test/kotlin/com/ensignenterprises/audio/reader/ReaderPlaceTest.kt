package com.ensignenterprises.audio.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import com.ensignenterprises.audio.platform.DesktopPreferences
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** Keeping the place: bookmarks, looking around and tapping the text. */
class ReaderPlaceTest : ReaderSceneTest() {
    private val saved get() = DeviceBookmarks(DesktopPreferences(folder.root.toPath().resolve("reader-bookmarks.properties")))[book.key]

    private fun bookmark() = click(376f, 26f)

    private fun nextChapter() = click(364f, 672f)

    private fun back() = click(180f, 77f)

    private fun picture(name: String) = System.getenv("READER_PICTURES")?.let { folder ->
        val data = onUi { scene.render(frame++ * 16_000_000L).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes } }
        Files.write(Path.of(folder, "$name.png"), data)
    }

    @Test
    fun oneTapAddsABookmarkAndAnotherTakesItAway() {
        settle()
        repeat(2) { page(forward = true) }
        val at = place
        bookmark()
        assertEquals(listOf(at.bookmark), saved)
        picture("bookmarked")
        page(forward = true)
        assertEquals("another page has none", 1, saved.size)
        bookmark()
        assertEquals(listOf(at.bookmark, place.bookmark), saved)
        reopen()
        picture("reopened")
        bookmark()
        assertEquals("the reopened page shows its own bookmark", listOf(at.bookmark), saved)
    }

    @Test
    fun lookingAtAnotherChapterKeepsThePlace() {
        settle()
        repeat(2) { page(forward = true) }
        val home = place
        nextChapter()
        page(forward = true)
        picture("looking")
        assertEquals(home, place)
        reopen()
        assertEquals("closing the book there loses nothing", home, place)
        nextChapter()
        back()
        page(forward = true)
        assertEquals("one tap leads back", home.chapter, place.chapter)
        assertTrue(place.isAfter(home))
    }

    @Test
    fun lookingAwayRightAfterAScrollKeepsWhatWasRead() {
        settle()
        onUi { turn(true) }
        settle(20)
        assertEquals("not saved yet", 0, place.item)
        onUi {
            scene.sendPointerEvent(PointerEventType.Press, Offset(364f, 672f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(364f, 672f))
        }
        settle(2)
        onUi { shown.value = false }
        settle()
        assertEquals(0, place.chapter)
        assertTrue("$place", place.item > 0)
    }

    @Test
    fun lookingAwayFromAPausedVoiceKeepsItsPlace() {
        settle()
        onUi {
            narration.voice = "Offline"
            narration.start(book, book.words.position(0, 2, 1), persist = { place = it })
        }
        settle()
        repeat(14) { page(forward = true) }
        onUi { narration.pause() }
        settle()
        val spoken = place
        assertEquals("the voice is still in the first chapter", 0, spoken.chapter)
        nextChapter()
        assertEquals(spoken, place)
        back()
        assertEquals(spoken, place)
    }

    @Test
    fun aTapOnTheBookSliderJumpsAtOnce() {
        settle()
        click(300f, 601f)
        click(245f, 77f)
        assertEquals(2, place.chapter)
    }

    @Test
    fun theLineGuideReachesTheEndOfTheBook() {
        settle()
        onUi { settings.value = settings.value.copy(lineGuide = true) }
        click(364f, 672f)
        click(364f, 672f)
        repeat(110) { page(forward = true, frames = 25) }
        picture("guide-end")
        // The button is off now, and a step back turns it on again.
        val end = pixels(620)
        page(forward = false)
        assertFalse(end.contentEquals(pixels(620)))
    }

    @Test
    fun stayingMovesThePlace() {
        settle()
        nextChapter()
        assertEquals(0, place.chapter)
        click(245f, 77f)
        assertEquals(1, place.chapter)
    }

    @Test
    fun tappingTheTextHidesTheControlsAndMovesNothing() {
        settle()
        repeat(2) { page(forward = true) }
        val before = place
        click(200f, 300f)
        picture("full")
        assertEquals(before, place)
        assertFalse(narration.playing)
        // The bookmark button isn't there now.
        bookmark()
        assertTrue(saved.isEmpty())
        click(200f, 300f)
        click(200f, 300f)
        bookmark()
        assertEquals(before, place)
    }

    @Test
    fun draggingTheBookSliderLooksAroundToo() {
        settle()
        page(forward = true)
        val home = place
        onUi {
            scene.sendPointerEvent(PointerEventType.Press, Offset(60f, 601f))
            (60..300 step 20).forEach { scene.sendPointerEvent(PointerEventType.Move, Offset(it.toFloat(), 601f)) }
        }
        settle(5)
        picture("dragging")
        onUi { scene.sendPointerEvent(PointerEventType.Release, Offset(300f, 601f)) }
        settle()
        picture("dragged")
        assertEquals(home, place)
        click(245f, 77f)
        assertEquals("stays where the slider was let go", 2, place.chapter)
    }

    @Test
    fun theLineGuideGoesDownThePageBeforeItTurns() {
        settle()
        onUi { settings.value = settings.value.copy(lineGuide = true) }
        settle()
        page(forward = true)
        val first = place
        picture("guide")
        var steps = 1
        while (place == first && steps < 40) {
            page(forward = true)
            steps++
        }
        assertNotEquals(first, place)
        assertTrue("$steps steps on a page", steps in 6..14)
    }

    @Test
    fun theContentsOpen() {
        settle()
        page(forward = true)
        bookmark()
        click(280f, 26f)
        picture("contents")
        click(120f, 420f)
    }
}
