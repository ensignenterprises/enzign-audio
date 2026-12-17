package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.infrastructure.ApiClient
import com.ensignenterprises.audio.library.ShelfEntry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.TimeUnit

class ServerListeningTest {
    private val server = MockWebServer().apply { start() }

    @After
    fun stop() {
        server.shutdown()
    }

    // Through the real generated client: a fake ProgressApi can't catch
    // Retrofit refusing a null body, which crashed the app on Play.
    @Test
    fun recordingAPlaySendsAnEmptyUpdate() {
        server.enqueue(MockResponse().setResponseCode(204))
        val api =
            ApiClient(baseUrl = server.url("/api/v1/").toString(), callFactory = OkHttpClient())
                .createService(ProgressApi::class.java)

        runBlocking { api.recordPlayed(ShelfEntry("book-1", "Synthetic Book", null, book = true)) }

        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/me/recents/book/book-1", request.path)
        assertEquals("{}", request.body.readUtf8())
    }
}
