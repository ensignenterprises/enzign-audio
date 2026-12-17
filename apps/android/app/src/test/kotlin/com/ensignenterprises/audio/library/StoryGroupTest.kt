package com.ensignenterprises.audio.library

import org.junit.Assert.assertEquals
import org.junit.Test

class StoryGroupTest {
    @Test
    fun keepServerDateOrderForUnnumberedStories() {
        val first = ShelfEntry("a", "Z 12-31-2023", "Writer", true)
        val books = listOf(first, first.copy(id = "b", title = "A 1-1-2024"))
        assertEquals(
            books,
            StoryGroup.AUTHORS
                .shelves(books)
                .values
                .single(),
        )
    }

    @Test
    fun seriesUseNumericOrderAndKeepUnknownPositionsLast() {
        val first = ShelfEntry("a", "Z", "Writer", true, narrator = "Reader", series = "Story", seriesIndex = 0.0)
        val books =
            listOf(
                first.copy(id = "b", title = "A", seriesIndex = 10.0),
                first.copy(id = "c", title = "B", series = "STORY", seriesIndex = 1.5),
                first.copy(id = "d", title = "C", seriesIndex = null, narrator = null),
                first,
            )
        val unrelated = first.copy(id = "other", artist = "Other writer")
        assertEquals(2, StoryGroup.SERIES.shelves(books + unrelated).size)
        val series = StoryGroup.SERIES.shelves(books)
        assertEquals(listOf("a", "c", "b", "d"), series.values.single().map { it.id })
        assertEquals(
            4,
            StoryGroup.AUTHORS
                .shelves(books)
                .getValue("Writer")
                .size,
        )
        assertEquals(
            3,
            StoryGroup.NARRATORS
                .shelves(books)
                .getValue("Reader")
                .size,
        )
    }
}
