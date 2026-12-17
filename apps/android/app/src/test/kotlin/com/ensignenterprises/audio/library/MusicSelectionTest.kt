package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicSelectionTest {
    private val track = LibraryTrack("1", "/media/one", "Night", 60000, "flac", false, emptyList(), artist = "Écho")
    private val songs =
        listOf(
            LibrarySong(track, "a", listOf("Live", "2020")),
            LibrarySong(track.copy(id = "2", title = "Day", codec = "mp3"), "a", listOf("Live2")),
            LibrarySong(track.copy(id = "3", title = "Dawn", artist = "Band"), "b", listOf("Live")),
            LibrarySong(track.copy(id = "4", title = "Water", collection = "Ocean"), "a", emptyList()),
        )

    @Test
    fun foldersKeepRootsAndSimilarNamesSeparate() {
        assertEquals(listOf("a", "b"), songs.subfolders(emptyList()))
        assertEquals(listOf("Live", "Live2"), songs.subfolders(listOf("a")))
        val live = listOf("a", "Live")
        assertEquals(listOf("2020"), songs.subfolders(live))
        assertEquals(listOf(track), songs.selectMusic(live, "", MusicSort.TITLE))
        assertEquals(emptyList<LibraryTrack>(), songs.selectMusic(live, "mp3", MusicSort.TITLE))
    }

    @Test
    fun storyFolderUsesServerOrderAndKeepsPartsTogether() {
        fun part(
            id: String,
            book: String,
            index: Int,
            folder: String,
        ): LibrarySong {
            val audio = track.copy(id = id, title = id, bookId = book, collection = "Tale")
            return LibrarySong(audio, "root", listOf(folder), partIndex = index)
        }
        val parts =
            listOf(
                part("Part 10", "one", 1, "Stories"),
                part("Other", "two", 0, "Stories2"),
                part("Part 2", "one", 0, "Stories"),
            )
        val inFolder = parts.selectSpoken(listOf("root", "Stories")).map { it.id }
        assertEquals(listOf("Part 2", "Part 10"), inFolder)
        assertEquals(listOf("Part 2", "Part 10", "Other"), parts.selectSpoken(emptyList()).map { it.id })
    }

    @Test
    fun selectionIncludesRootTracksAndFiltersAcrossFields() {
        fun ids(text: String) = songs.selectMusic(emptyList(), text, MusicSort.TITLE).map { it.id }
        assertEquals(listOf("3", "2", "1", "4"), ids(""))
        assertEquals(listOf("2"), ids(" MP3 "))
        assertEquals(listOf("4"), ids("ocean"))
        assertEquals(listOf("3"), ids("band"))
        assertEquals(listOf("1"), ids("night"))
    }
}
