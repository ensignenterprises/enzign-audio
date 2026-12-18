package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryChapter
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryStoryFolder
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.playback.storyFolderQueue
import com.ensignenterprises.audio.playback.storyResume
import com.ensignenterprises.audio.progress.BookPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoryFolderProgressTest {
    @Test
    fun seriesResumesInOrderWithoutRepeatingFinishedVolumes() {
        val earlier = BookPosition("one", "a", 50, 500)
        val latest = BookPosition("two", "b", 80, 1000)
        val finished = BookPosition("three", "c", 100, 1500, finished = true)
        val progress = listOf(earlier, latest, finished).associateBy { it.bookId }
        val ids = listOf("one", "two", "three", "four", "four")
        assertEquals(listOf("two", "four"), seriesPlaybackOrder(ids, progress))
        assertEquals(ids.distinct(), seriesPlaybackOrder(ids, emptyMap()))
        assertEquals(listOf("three"), seriesPlaybackOrder(listOf("three"), progress))
    }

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
    fun folderPlaybackUsesServerOrderAcrossBooksAndParts() {
        fun song(
            title: String,
            book: String,
            storyIndex: Int,
            part: Int = 0,
        ) = LibrarySong(track(title, book).copy(title = title), "root", listOf("Tale"), part, storyIndex)
        val songs =
            listOf(
                song("Part 10", "ten", 2),
                song("Opening, file 2", "opening", 0, 1),
                song("Part 2", "two", 1),
                song("Opening, file 1", "opening", 0),
            )
        assertEquals(
            listOf("Opening, file 1", "Opening, file 2", "Part 2", "Part 10"),
            songs.selectSpoken(listOf("root", "Tale")).map { it.title },
        )
    }

    @Test
    fun queueResumesTheNextBookAtItsSavedFileAndOffset() {
        val stories = listOf(story("first", "one"), story("next", "two", "three"), story("finished", "four"))
        val saved = BookPosition("next", "three", 1_800_000, 100, rate = 1.25f)
        val finished = BookPosition("finished", "four", 1_800_000, 200, finished = true)
        val queue = storyFolderQueue(stories, 0, mapOf("next" to saved, "finished" to finished))
        val resume = requireNotNull(queue.entries.storyResume(0, 1))
        assertEquals("three", queue.entries[1 + resume.partOffset].track.id)
        assertEquals(1_800_000L, resume.positionMs)
        assertNull(queue.entries.storyResume(1, 2))
        assertNull(queue.entries.storyResume(2, 3))

        val selected = storyFolderQueue(stories, 1, mapOf("next" to saved))
        assertEquals(2, selected.index)
        assertEquals(1_800_000L, selected.positionMs)
        assertEquals(1.25f, selected.speed)
    }

    @Test
    fun searchingByChapterKeepsTheOriginalIndexAndWholeFolderContinue() {
        val stories = listOf(story("First", "one"), story("Second", "two"), story("Third", "Moonlit Shore"))
        val visible = stories.matchingStories(" MOONLIT ")
        val positions = listOf(BookPosition("First", "one", 50, 500), null, null)
        assertEquals(listOf(2), visible.map { it.index })
        assertEquals(0, nextStoryIndex(positions))
        val queue = storyFolderQueue(stories, visible.single().index, emptyMap())
        assertEquals(
            "Moonlit Shore",
            queue.entries[queue.index]
                .track.chapters
                .single()
                .title,
        )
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

    private fun story(
        id: String,
        vararg parts: String,
    ) = LibraryBookDetail(LibraryBook(id, id, parts.size, 3_600_000, false), parts.map { track(it, id) })

    private fun track(
        id: String,
        book: String,
    ) = LibraryTrack(
        id,
        "/api/v1/media/test",
        "File",
        3_600_000,
        "aac",
        false,
        listOf(LibraryChapter(id, 0, 1_000)),
        collection = book,
        bookId = book,
    )
}
