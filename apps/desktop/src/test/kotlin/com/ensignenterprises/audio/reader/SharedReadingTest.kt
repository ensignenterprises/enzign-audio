package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.playback.PlaybackProgress
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException

class SharedReadingTest {
    @Test
    fun retriesUnsavedNoteWithNextPositionChange() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                val reading = """{"chapter":0,"item":0,"offset":0,"percent":0,"revision":0,"marks":[]}"""
                server.enqueue(MockResponse().setBody(reading))
                server.enqueue(MockResponse().setBody("Book"))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(MockResponse().setBody(reading.replace("\"revision\":0", "\"revision\":1")))
                val session = connection.ebooks.openShared(Ebook("example", "Book", Ebook.Format.txt, 4))
                assertEquals(0, session.document.book.position.offset)
                val result = runCatching { session.save { it.copy(marks = listOf(EbookMark(0, 1, "Keep this"))) } }
                assertTrue(result.exceptionOrNull() is HttpException)
                session.save { it.copy(item = 1, offset = 1) }
                repeat(3) { server.request() }
                val request = server.request().body.readUtf8()
                assertTrue(request.contains("Keep this"))
                assertTrue(request.contains("\"item\":1"))
                assertTrue(request.contains("\"offset\":1"))
            }
        }
    }

    @Test
    fun mediaKeyPlayStopsNarration() = runBlocking {
        val progress = MutableStateFlow(PlaybackProgress())
        var stopped = false
        withTimeout(2000) {
            stopSpeechOnPlayback(progress) {
                try {
                    progress.value = PlaybackProgress(showPlay = false)
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            }
        }
        assertTrue(stopped)
    }
}
