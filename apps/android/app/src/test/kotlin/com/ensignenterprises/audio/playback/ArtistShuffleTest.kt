package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryArtist
import com.ensignenterprises.audio.api.models.LibraryArtistTracksPage
import com.ensignenterprises.audio.api.models.LibraryTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

class ArtistShuffleTest {
    @Test
    fun includesEveryPageButSkipsBooksDuplicatesAndOtherArtists() =
        runBlocking {
            val artist = LibraryArtist("one", "Singer")
            val song = LibraryTrack("a", "/media/a", "First", 1000, "aac", false, emptyList(), artistId = artist.id)
            val pages = mutableListOf<Int>()
            val type = LibraryApi::class.java
            val api =
                Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, _, args ->
                    val offset = args[2] as Int
                    pages.add(offset)
                    if (offset == 0) {
                        LibraryArtistTracksPage(artist, listOf(song, song.copy(id = "spoken", bookId = "book")), 2)
                    } else {
                        val guest = song.copy(id = "guest", artistId = "two")
                        LibraryArtistTracksPage(artist, listOf(song, guest, song.copy(id = "b")))
                    }
                } as LibraryApi
            assertEquals(listOf("a", "b"), api.artistMusic(artist.id).map { it.id })
            assertEquals(listOf(0, 2), pages)
        }
}
