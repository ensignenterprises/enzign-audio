package com.ensignenterprises.audio.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookPoseTest {
    private val spine = ShelfSpot(left = 40f, top = 300f, width = 38f, height = 178f, faceOut = false)

    private fun BookStage.corner(face: BookFace, time: Float, u: Float, v: Float) = project(face, pose(time)).map(u, v)

    @Test
    fun theFrontOfTheCoverIsNeverDrawnOnceItHasTurnedOver() {
        val stage = BookStage(390f, 800f, spine)
        var turned = false
        for (step in 0..200) {
            val pose = stage.pose(step / 200f)
            val front = stage.project(BookFace.COVER, pose).facesReader
            val inside = stage.project(BookFace.INSIDE, pose).facesReader
            assertFalse("Both sides at once at $step", front && inside)
            if (inside) turned = true
            if (turned) assertFalse("The title shows through at $step", front)
        }
        assertTrue(turned)
        // The lining reads the right way round: its hinge side is on the right.
        val inside = stage.project(BookFace.INSIDE, stage.pose(1f))
        assertTrue(inside.map(0f, 0f).first < inside.map(stage.coverWidth, 0f).first)
    }

    @Test
    fun aBookLeavesFromExactlyWhereItStood() {
        val stage = BookStage(390f, 800f, spine)
        val top = stage.corner(BookFace.SPINE, 0f, 0f, 0f)
        val bottom = stage.corner(BookFace.SPINE, 0f, stage.thickness, stage.coverHeight)
        assertEquals(40f, top.first, 0.1f)
        assertEquals(300f, top.second, 0.1f)
        assertEquals(78f, bottom.first, 0.1f)
        assertEquals(478f, bottom.second, 0.1f)

        val face = BookStage(390f, 800f, ShelfSpot(100f, 90f, 98f, 151f, faceOut = true))
        val corner = face.corner(BookFace.COVER, 0f, 0f, 0f)
        assertEquals(100f, corner.first, 0.1f)
        assertEquals(90f, corner.second, 0.1f)
    }

    @Test
    fun aLeaningBookStandsOnItsCorner() {
        val stage = BookStage(390f, 800f, spine.copy(lean = -6.5f))
        val foot = stage.corner(BookFace.SPINE, 0f, 0f, stage.coverHeight)
        assertEquals(40f, foot.first, 0.1f)
        assertEquals(478f, foot.second, 0.1f)
        assertTrue(stage.corner(BookFace.SPINE, 0f, 0f, 0f).first < 25f)
    }

    @Test
    fun theOpenBookFitsSmallAndLargeScreens() {
        for ((width, height) in listOf(320f to 480f, 390f to 800f, 800f to 360f, 1400f to 900f)) {
            val stage = BookStage(width, height, null)
            val left = stage.corner(BookFace.INSIDE, 1f, 0f, 0f)
            val right = stage.corner(BookFace.BACK, 1f, stage.coverWidth, stage.coverHeight)
            assertTrue("$width by $height", left.first >= 0 && left.second >= 0)
            assertTrue("$width by $height", right.first <= width && right.second <= height)
        }
    }

    @Test
    fun onlyTheBookItselfCatchesATapWhileItMoves() {
        val stage = BookStage(390f, 800f, spine)
        assertTrue(stage.holds(59f, 390f, stage.pose(0f)))
        // Where the open book will lie, but it isn't there yet.
        assertFalse(stage.holds(280f, stage.centerY, stage.pose(0.1f)))
        assertTrue(stage.holds(195f, stage.centerY, stage.pose(1f)))
        assertTrue(stage.holds(60f, stage.centerY, stage.pose(1f)))
        assertFalse(stage.holds(195f, 700f, stage.pose(1f)))
    }

    @Test
    fun anAbsurdPartNumberIsPartOfTheName() {
        assertEquals(null, readerSeries("Vol. 07 — Saga - Part 2147483647")?.part)
        assertEquals(null, readerSeries("Vol. 07 — Saga - Part 99999999999999999999")?.part)
    }

    @Test
    fun bothPartsOfAVolumeStayInTheirSet() {
        val titles =
            listOf(
                "Vol. 07 — Synthetic Lectures - Part 2 of 2",
                "Vol. 08 — Synthetic Lectures",
                "Vol. 07 — Synthetic Lectures - Part 1 of 2",
            )
        val books = titles.mapIndexed { index, title -> ReaderBook(index.toLong(), title, ReaderPosition(), 0) }
        val shelf = readerShelves(books).single()
        assertEquals("Synthetic Lectures", shelf.title)
        assertEquals(listOf(7 to 1, 7 to 2, 8 to null), shelf.books.map { it.volume to it.part })
        // On its own, a part is still the number in a series.
        assertEquals(ReaderSeries("Saga", 2), readerSeries("Saga, Part 2"))
    }

    @Test
    fun onlyTheTwoOriginalsGetPhotographedCovers() {
        assertEquals(ShelfPicture.JOURNAL_COVER, bookLook("Journal of Discourses").cover)
        assertEquals(ShelfPicture.MORMON_COVER, bookLook("The Book of Mormon: Another Testament").cover)
        assertEquals(null, bookLook("Book of Mormon Stories").cover)
        assertEquals(bookLook("Saga"), bookLook("saga"))
    }

    @Test
    fun shelvesHoldEveryBookAndStayWithinTheirWidth() {
        val books = List(40) { readerSpine(ReaderBook(it.toLong(), "Saga, Volume ${it + 1}", ReaderPosition(), 0)) }
        val rows = shelfRows(books, 300f)
        assertEquals(books, rows.flatten())
        assertTrue(rows.all { row -> row.sumOf { spineWidth(it) + 1 } <= 300 })
    }
}
