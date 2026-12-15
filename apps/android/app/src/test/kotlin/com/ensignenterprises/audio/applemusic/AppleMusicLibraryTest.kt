package com.ensignenterprises.audio.applemusic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppleMusicLibraryTest {
    private val server = MockWebServer().apply { start() }
    private var user: String? = "user-token"
    private val rejected = mutableListOf<String>()
    private val library =
        AppleMusicLibrary(
            OkHttpClient(),
            "developer-token",
            { user },
            { rejected += it },
            server.url("/"),
            Dispatchers.Unconfined,
        )

    @After
    fun stop() = server.shutdown()

    private fun respond(
        body: String,
        code: Int = 200,
    ) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test
    fun readsPlaylistsWithBothTokensAndPrefersTheCatalogueId() =
        runBlocking {
            respond(
                """
                {"data":[
                  {"id":"p.1","attributes":{"name":"Road trip","artwork":{"url":"https://is1-ssl.mzstatic.com/image/{w}x{h}bb.jpg"},
                   "playParams":{"id":"p.1","kind":"playlist","globalId":"pl.u-global"}},
                   "relationships":{"catalog":{"data":[{"id":"pl.catalog"}]}}},
                  {"id":"p.2","attributes":{"name":"Mine only","artwork":{"url":"https://evil.example/{w}.jpg"}}},
                  {"id":"p.3","attributes":{"name":""}}
                ],"next":"/v1/me/library/playlists?offset=100"}
                """.trimIndent(),
            )
            val page = library.load(AppleMusicShelf.PLAYLISTS) as AppleMusicLoad.Loaded
            val request = server.takeRequest()
            assertEquals("/v1/me/library/playlists?limit=100&include=catalog", request.path)
            assertEquals("Bearer developer-token", request.getHeader("Authorization"))
            assertEquals("user-token", request.getHeader("Music-User-Token"))
            assertEquals(listOf("p.1", "p.2"), page.items.map { it.id })
            assertEquals("pl.catalog", page.items[0].catalogId)
            assertEquals("https://is1-ssl.mzstatic.com/image/300x300bb.jpg", page.items[0].artwork)
            assertNull(page.items[1].catalogId)
            assertNull(page.items[1].artwork)
            assertEquals("/v1/me/library/playlists?offset=100", page.next)
        }

    @Test
    fun followsOnlyApplesOwnNextLinks() =
        runBlocking {
            respond("""{"data":[{"id":"l.1","attributes":{"name":"Album","artistName":"Band"}}]}""")
            val next = "/v1/me/library/albums?offset=100"
            val page = library.load(AppleMusicShelf.ALBUMS, next) as AppleMusicLoad.Loaded
            assertEquals("/v1/me/library/albums?offset=100", server.takeRequest().path)
            assertEquals("Band", page.items.single().subtitle)
            assertNull(page.next)
            for (foreign in listOf(
                "https://evil.example/v1/me/library/albums?offset=1",
                "//evil.example/v1/me/library/albums?offset=1",
                "/v1/me/library/playlists?offset=1",
                "/v1/me/library/albums/../../../x?offset=1",
            )) {
                assertEquals(AppleMusicLoad.Loaded(emptyList(), null), library.load(AppleMusicShelf.ALBUMS, foreign))
            }
            assertEquals(1, server.requestCount)
        }

    @Test
    fun explainsWhatWentWrong() =
        runBlocking {
            val expected =
                mapOf(
                    401 to AppleMusicLoadProblem.BUILD_KEY,
                    429 to AppleMusicLoadProblem.RATE_LIMITED,
                    500 to AppleMusicLoadProblem.NETWORK,
                    403 to AppleMusicLoadProblem.SIGNED_OUT,
                )
            for ((code, problem) in expected) {
                respond("", code)
                assertEquals(AppleMusicLoad.Failed(problem), library.load(AppleMusicShelf.ALBUMS))
            }
            respond("not json")
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.NETWORK), library.load(AppleMusicShelf.ALBUMS))
            assertEquals(listOf("user-token"), rejected)
        }

    @Test
    fun signedOutMakesNoRequest() =
        runBlocking {
            user = null
            val load = library.load(AppleMusicShelf.PLAYLISTS)
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.SIGNED_OUT), load)
            assertEquals(0, server.requestCount)
        }
}
