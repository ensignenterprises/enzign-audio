package com.ensignenterprises.audio.library

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryNavigationTest {
    private val album = ShelfEntry("1", "Western Light", "Mara Vale", false)
    private val book = ShelfEntry("1", "The Last Beacon", "Elin Ward", true)
    private val nav =
        LibraryNavigation(
            mutableStateOf(Destination.HOME),
            mutableStateOf(emptyList()),
            mutableStateOf(""),
            mutableStateOf(null),
            mutableStateOf(""),
            mutableStateOf(emptyList()),
        )

    @Test
    fun recentsReturnsToItsSourceEvenAfterSearching() {
        for (source in listOf(Destination.HOME, Destination.MORE)) {
            nav.navigate(source)
            nav.navigate(Destination.RECENT)
            nav.search()
            nav.back()
            assertEquals(Destination.RECENT, nav.page)
            nav.back()
            assertEquals(source, nav.page)
        }
    }

    @Test
    fun searchReturnsFromDetailToQueryThenToSource() {
        nav.navigate(Destination.ARTISTS)
        nav.search("Mara")
        nav.open(album)
        assertEquals("album/1", nav.selected)
        nav.back()
        assertNull(nav.selected)
        assertEquals(Destination.SEARCH, nav.page)
        assertEquals("Mara", nav.query)
        nav.back()
        assertEquals(Destination.ARTISTS, nav.page)
        nav.back()
        assertEquals(Destination.MORE, nav.page)
    }

    @Test
    fun switchingTabsDismissesDetailAndReaderReturnsToStories() {
        nav.open(book)
        nav.navigate(Destination.STORIES)
        assertNull(nav.selected)
        nav.navigate(Destination.READER)
        nav.back()
        assertEquals(Destination.STORIES, nav.page)
    }

    @Test
    fun libraryFoldersReturnToMore() {
        nav.navigate(Destination.MORE)
        nav.navigate(Destination.FOLDERS)
        assertEquals(true, nav.showBack)
        nav.back()
        assertEquals(Destination.MORE, nav.page)
    }

    @Test
    fun playerDetailsAndStoryFoldersReturnToTheirSource() {
        nav.navigate(Destination.STORIES)
        nav.open("author-for/1", "Elin Ward")
        nav.open(book)
        nav.back()
        assertEquals("author-for/1", nav.selected)
        assertEquals("Elin Ward", nav.title)
        nav.back()
        nav.navigate(Destination.STORY_FOLDERS)
        nav.back()
        assertEquals(Destination.STORIES, nav.page)
    }

    @Test
    fun recentsKeepSeparateNamespacesAndRefreshMetadata() {
        val revised = album.copy(title = "A New Title")
        assertEquals(listOf(revised, book), listOf(album).promote(book).promote(revised))
    }
}
