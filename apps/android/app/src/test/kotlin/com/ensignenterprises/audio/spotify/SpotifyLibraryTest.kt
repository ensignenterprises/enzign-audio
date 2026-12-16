package com.ensignenterprises.audio.spotify

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class SpotifyLibraryTest {
    private val server = MockWebServer().apply { start() }
    private val rejected = mutableListOf<String?>()
    private var token: String? = "a1"
    private var tokenFailure: IOException? = null

    private val library =
        SpotifyLibrary.create(
            token = { refused ->
                rejected += refused
                tokenFailure?.let { throw it }
                if (refused != null) token = "a2"
                token
            },
            http = OkHttpClient(),
            baseUrl = server.url("/").toString(),
        )

    @After
    fun stop() = server.shutdown()

    @Test
    fun artworkUsesOnlySpotifyCdnsOverHttps() {
        val allowed = "https://mosaic.scdn.co/cover"
        assertEquals(allowed, allowed.spotifyArtworkUrl())
        val rejected =
            listOf(
                "http://mosaic.scdn.co/cover",
                "https://mosaic.scdn.co.example.com/cover",
                "https://evil.example/cover",
                "https://mosaic.scdn.co:8443/cover",
                "https://name@mosaic.scdn.co/cover",
            )
        rejected.forEach { assertNull(it.spotifyArtworkUrl()) }
    }

    @Test
    fun playlistsUseTheRenamedItemsFieldAndKeepSpotifysOwnNames() =
        runBlocking {
            server.enqueue(
                json(
                    """{"items":[
                    {"name":"Road Trip","uri":"spotify:playlist:p1","owner":{"display_name":"Sam"},"items":{"total":12},
                     "images":[{"url":"https://i.scdn.co/big","width":640},{"url":"https://i.scdn.co/mid","width":300},
                               {"url":"http://i.scdn.co/insecure","width":300}],
                     "external_urls":{"spotify":"https://open.spotify.com/playlist/p1"}},
                    {"name":"","uri":"spotify:playlist:blank"},
                    null,
                    {"name":"Elsewhere","uri":"https://evil.example/p",
                     "external_urls":{"spotify":"https://evil.example/p"}}
                    ],"next":null,"offset":0,"total":4}""",
                ),
            )
            val page = library.load(SpotifyShelf.PLAYLISTS, 0) as SpotifyLoad.Loaded
            assertEquals(
                listOf(
                    SpotifyItem(
                        uri = "spotify:playlist:p1",
                        title = "Road Trip",
                        subtitle = "Sam",
                        artwork = "https://i.scdn.co/mid",
                        link = "https://open.spotify.com/playlist/p1",
                    ),
                ),
                page.items,
            )
            assertNull(page.nextOffset)
            val request = server.takeRequest()
            assertEquals("/v1/me/playlists?limit=50&offset=0", request.path)
            assertEquals("Bearer a1", request.getHeader("Authorization"))
        }

    @Test
    fun likedSongsCarryTheirArtistsAlbumArtAndExplicitLabel() =
        runBlocking {
            server.enqueue(
                json(
                    """{"items":[{"track":{"name":"Song","uri":"spotify:track:t1","explicit":true,
                    "artists":[{"name":"A"},{"name":"B"}],"album":{"images":[{"url":"https://i.scdn.co/a"}]},
                    "external_urls":{"spotify":"https://open.spotify.com/track/t1"}}}],
                    "next":"https://api.spotify.com/v1/me/tracks?offset=50","offset":50,"total":120}""",
                ),
            )
            val page = library.load(SpotifyShelf.SONGS, 50) as SpotifyLoad.Loaded
            val song = page.items.single()
            assertEquals("A, B", song.subtitle)
            assertEquals("https://i.scdn.co/a", song.artwork)
            assertEquals(true, song.explicit)
            assertEquals(51, page.nextOffset)
            assertEquals("/v1/me/tracks?limit=50&offset=50", server.takeRequest().path)
        }

    @Test
    fun savedAlbumsLoad() =
        runBlocking {
            server.enqueue(
                json(
                    """{"items":[{"album":{"name":"Record","uri":"spotify:album:x","artists":[{"name":"C"}]}}],
                    "next":null,"total":1}""",
                ),
            )
            val page = library.load(SpotifyShelf.ALBUMS, 0) as SpotifyLoad.Loaded
            assertEquals("Record", page.items.single().title)
            assertEquals("/v1/me/albums?limit=50&offset=0", server.takeRequest().path)
        }

    @Test
    fun aTurnedDownTokenIsRefreshedOnceAndTheCallRetried() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(json("""{"items":[],"next":null,"total":0}"""))
            val page = library.load(SpotifyShelf.ALBUMS, 0) as SpotifyLoad.Loaded
            assertEquals(emptyList<SpotifyItem>(), page.items)
            assertEquals(listOf(null, "a1"), rejected)
            assertEquals("Bearer a1", server.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer a2", server.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun spotifysAnswersBecomeProblemsTheScreenCanExplain() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(403))
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.NOT_ALLOWED), library.load(SpotifyShelf.PLAYLISTS, 0))
            server.enqueue(MockResponse().setResponseCode(429))
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.RATE_LIMITED), library.load(SpotifyShelf.PLAYLISTS, 0))
            server.enqueue(MockResponse().setResponseCode(502))
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK), library.load(SpotifyShelf.PLAYLISTS, 0))
            server.enqueue(json("""{"items":"#"}"""))
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK), library.load(SpotifyShelf.PLAYLISTS, 0))
        }

    @Test
    fun aSignedOutAccountMakesNoCall() =
        runBlocking {
            token = null
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.SIGNED_OUT), library.load(SpotifyShelf.SONGS, 0))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun aRefreshThatCannotReachSpotifyIsANetworkProblem() =
        runBlocking {
            tokenFailure = IOException("offline")
            assertEquals(SpotifyLoad.Failed(SpotifyLoadProblem.NETWORK), library.load(SpotifyShelf.SONGS, 0))
        }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
