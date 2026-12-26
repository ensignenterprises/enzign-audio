package com.ensignenterprises.audio.applemusic

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppleMusicSongsTest {
    private fun song(
        title: String,
        artist: String,
    ) = AppleMusicItem("i.$title", AppleMusicKind.SONG, title, artist, null, null, "Harbour")

    @Test
    fun songsShowOnceEveryPageIsThere() =
        runBlocking {
            val asked = mutableListOf<String?>()
            val songs =
                AppleMusicSongs { next ->
                    asked += next
                    if (next == null) {
                        AppleMusicLoad.Loaded(listOf(song("One", "Ana")), "/more")
                    } else {
                        AppleMusicLoad.Loaded(listOf(song("Two", "Ben")), null)
                    }
                }
            songs.load()
            assertEquals(listOf(null, "/more"), asked)
            assertEquals(listOf("One", "Two"), songs.songs?.map { it.title })
            assertEquals(listOf("Ana", "Ben"), songs.artists.map { it.name })
        }

    @Test
    fun aFailedPageShowsTheProblemAndCanBeTriedAgain() =
        runBlocking {
            var online = false
            val songs =
                AppleMusicSongs { next ->
                    when {
                        next == null -> AppleMusicLoad.Loaded(listOf(song("One", "Ana")), "/more")
                        online -> AppleMusicLoad.Loaded(emptyList(), null)
                        else -> AppleMusicLoad.Failed(AppleMusicLoadProblem.NETWORK)
                    }
                }
            songs.load()
            assertNull(songs.songs)
            assertEquals(AppleMusicLoadProblem.NETWORK, songs.problem)
            online = true
            songs.load()
            assertNull(songs.problem)
            assertEquals(1, songs.songs?.size)
        }

    @Test
    fun aSearchLooksAtTheTitleArtistAndAlbum() {
        val song = song("Lantern", "Ana")
        assertEquals(listOf(true, true, true, false), listOf("lant", "ANA", "harb", "ben").map(song::matches))
    }
}
