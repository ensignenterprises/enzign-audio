package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibraryStoryFolder
import com.ensignenterprises.audio.progress.BookPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoryFolderProgressTest {
    @Test
    fun continuationUsesMostRecentUnfinishedStoryBeforeFallbacks() {
        val earlier = BookPosition("earlier", "track1", 50, 500)
        val latest = BookPosition("latest", "track2", 80, 1000)
        val finished = BookPosition("finished", "track3", 100, 1500, finished = true)
        assertEquals(2, nextStoryIndex(listOf(null, earlier, latest, finished)))
        assertEquals(0, nextStoryIndex(listOf(latest, null, earlier, finished)))
        assertEquals(2, nextStoryIndex(listOf(null, finished, null)))
        assertEquals(0, nextStoryIndex(listOf(null, finished)))
        assertEquals(0, nextStoryIndex(listOf(finished)))
        assertEquals(0, nextStoryIndex(listOf(null, null)))
        assertNull(nextStoryIndex(emptyList()))
    }

    @Test
    fun aFolderOccupiesOneShelfCardEvenAcrossPages() {
        val tale = LibraryStoryFolder("root", "Tale", "Tale")
        val anotherRoot = tale.copy(rootId = "other")
        val entries =
            listOf(
                ShelfEntry("part2", "Part 2", null, true, folder = tale),
                ShelfEntry("standalone", "Standalone", null, true),
                ShelfEntry("part10", "Part 10", null, true, folder = tale),
                ShelfEntry("unrelated", "Other Part", null, true, folder = anotherRoot),
            )
        assertEquals(
            listOf("story-folder/root/Tale", "book/standalone", "story-folder/other/Tale"),
            entries.storyCards().map { it.key },
        )
    }
}
