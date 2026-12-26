package com.ensignenterprises.audio.applemusic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    fun returningWhileACancelledRequestIsStillClosingLoadsTheShelf() =
        runBlocking {
            val entered = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val http =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        if (entered.count > 0) {
                            entered.countDown()
                            check(finish.await(5, TimeUnit.SECONDS))
                            throw CancellationException("left the page")
                        }
                        chain.proceed(chain.request())
                    }.build()
            val source = AppleMusicLibrary(http, "dev", { user }, {}, server.url("/"))
            val shelf = AppleMusicShelfState(AppleMusicShelf.ALBUMS, source)
            respond("""{"data":[]}""")
            val old = launch(start = CoroutineStart.UNDISPATCHED) { shelf.loadMore() }
            check(entered.await(5, TimeUnit.SECONDS))
            old.cancel()
            val reopened = launch(start = CoroutineStart.UNDISPATCHED) { shelf.loadMore() }
            finish.countDown()
            reopened.join()
            assertEquals(false, shelf.hasMore)
        }

    @Test
    fun leavingAShelfDuringLoadingAllowsItToLoadWhenReopened() =
        runBlocking {
            var first = true
            val http =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        if (first) {
                            first = false
                            throw CancellationException("tab changed")
                        }
                        chain.proceed(chain.request())
                    }.build()
            val source = AppleMusicLibrary(http, "dev", { user }, {}, server.url("/"), Dispatchers.Unconfined)
            val shelf = AppleMusicShelfState(AppleMusicShelf.ALBUMS, source)
            try {
                shelf.loadMore()
            } catch (_: CancellationException) {
                // Re-open the same shelf.
            }
            respond("""{"data":[{"id":"l.1","attributes":{"name":"Album"}}]}""")
            shelf.loadMore()
            assertEquals("Album", shelf.items.single().title)
        }

    @Test
    fun catalogSearchUsesTheSignedInStorefrontAndOnlySendsTheTermToApple() =
        runBlocking {
            respond("""{"data":[{"id":"ca"}]}""")
            respond(
                """
                {"results":{"songs":{"data":[
                  {"id":"42","type":"songs","attributes":{"name":"Lantern","artistName":"Ana"}},
                  {"id":"42","type":"songs","attributes":{"name":"Duplicate"}},
                  {"id":"43","type":"music-videos","attributes":{"name":"Not audio"}},
                  {"id":"../bad","type":"songs","attributes":{"name":"Invalid"}}
                ]}}}
                """.trimIndent(),
            )
            val results = library.search("  A & B?  ") as AppleMusicLoad.Loaded
            val storefront = server.takeRequest()
            assertEquals("/v1/me/storefront", storefront.path)
            assertEquals("user-token", storefront.getHeader("Music-User-Token"))
            val request = server.takeRequest()
            assertEquals("/v1/catalog/ca/search", request.requestUrl?.encodedPath)
            assertEquals("A & B?", request.requestUrl?.queryParameter("term"))
            assertEquals("songs", request.requestUrl?.queryParameter("types"))
            assertEquals("Bearer developer-token", request.getHeader("Authorization"))
            assertNull(request.getHeader("Music-User-Token"))
            val song = results.items.single()
            assertEquals("42", song.catalogId)
            assertEquals("Lantern", song.title)
            assertEquals(AppleMusicKind.SONG, song.kind)
        }

    @Test
    fun catalogRejectsForeignStorefrontsAndRedirectsAndPreservesSignInOnDeveloperErrors() =
        runBlocking {
            assertEquals(AppleMusicLoad.Loaded(emptyList(), null), library.search(" "))
            respond("""{"data":[{"id":"../../bad"}]}""")
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.NETWORK), library.search("first"))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/other")))
            respond("""{"data":[{"id":"us"}]}""")
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.NETWORK), library.search("second"))
            respond("", 403)
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.BUILD_KEY), library.search("third"))
            assertEquals(emptyList<String>(), rejected)
            user = null
            assertEquals(AppleMusicLoad.Failed(AppleMusicLoadProblem.SIGNED_OUT), library.search("fourth"))
            assertEquals(4, server.requestCount)
        }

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
    fun readsTheSongsOfAPlaylistInOrder() =
        runBlocking {
            val playlist = AppleMusicItem("p.1", AppleMusicKind.PLAYLIST, "Road trip", "", null, null)
            respond(
                """
                {"data":[
                  {"id":"i.1","type":"library-songs","attributes":{"name":"One","artistName":"Ana","albumName":"Harbour",
                   "playParams":{"id":"i.1","kind":"song","catalogId":"1440"}}},
                  {"id":"i.2","type":"library-songs","attributes":{"name":"My upload","artistName":"Ben"}},
                  {"id":"i.3","type":"library-music-videos","attributes":{"name":"Video","playParams":{"catalogId":"1441"}}},
                  {"id":"i.1","type":"library-songs","attributes":{"name":"One","playParams":{"catalogId":"1440"}}}
                ],"next":"/v1/me/library/playlists/p.1/tracks?offset=100"}
                """.trimIndent(),
            )
            val page = library.songs(playlist) as AppleMusicLoad.Loaded
            assertEquals("/v1/me/library/playlists/p.1/tracks?limit=100", server.takeRequest().path)
            assertEquals(listOf("1440", null, null, "1440"), page.items.map { it.catalogId })
            assertEquals("Ana", page.items[0].subtitle)
            assertEquals("Harbour", page.items[0].album)

            respond("""{"data":[]}""")
            assertEquals(AppleMusicLoad.Loaded(emptyList(), null), library.songs(playlist, page.next))
            assertEquals(page.next, server.takeRequest().path)
            // Another playlist's path isn't this one's next page.
            library.songs(playlist, "/v1/me/library/playlists/p.2/tracks?offset=100")
            assertEquals(2, server.requestCount)
        }

    @Test
    fun aPlaylistWithoutSongsIsEmptyRatherThanBroken() =
        runBlocking {
            respond("""{"errors":[{"status":"404"}]}""", 404)
            val album = AppleMusicItem("l.1", AppleMusicKind.ALBUM, "Album", "Band", null, null)
            assertEquals(AppleMusicLoad.Loaded(emptyList(), null), library.songs(album))
            assertEquals("/v1/me/library/albums/l.1/tracks?limit=100", server.takeRequest().path)
            library.songs(album.copy(id = "../../x"))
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
