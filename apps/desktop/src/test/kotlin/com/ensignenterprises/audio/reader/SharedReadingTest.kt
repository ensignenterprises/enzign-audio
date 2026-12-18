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
import org.junit.Assert.assertNull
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
    fun reopeningAnActiveSessionKeepsBothHighlights() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                val initial = """{"chapter":0,"item":0,"offset":0,"percent":0,"revision":0,"marks":[]}"""
                val firstSaved = """{"chapter":0,"item":0,"offset":0,"percent":0,"revision":1,"marks":[{"chapter":0,"item":1,"note":"First note"}]}"""
                val secondSaved = """{"chapter":0,"item":0,"offset":0,"percent":0,"revision":2,"marks":[{"chapter":0,"item":1,"note":"First note"},{"chapter":0,"item":2,"note":"Second note"}]}"""
                server.enqueue(MockResponse().setBody(initial))
                server.enqueue(MockResponse().setBody("First paragraph.\n\nSecond paragraph."))
                server.enqueue(MockResponse().setBody(firstSaved))
                server.enqueue(MockResponse().setBody(secondSaved))
                val session = connection.ebooks.openShared(Ebook("example", "Book", Ebook.Format.txt, 34))
                val speech = WaitingNarrator()
                val narration = ReaderNarration(this, { speech })
                narration.voice = "Offline"
                narration.start(session.document, session.document.book.position, persist = {}, shared = session)
                try {
                    withTimeout(2000) { speech.started.await() }
                    val first = ReadingTools(session.document, session)
                    first.marks = listOf(EbookMark(0, 1, "First note"))
                    session.save { it.copy(marks = first.marks) }

                    val attached = checkNotNull(narration.sharedReading)
                    val reopened = ReadingTools(attached.document, attached)
                    reopened.marks = reopened.marks + EbookMark(0, 2, "Second note")
                    val saved = attached.save { it.copy(marks = reopened.marks) }
                    assertEquals(listOf("First note", "Second note"), saved.marks.map { it.note })
                    repeat(3) { server.request() }
                    val request = server.request().body.readUtf8()
                    assertTrue(request.contains("First note"))
                    assertTrue(request.contains("Second note"))
                } finally {
                    narration.close()
                }
            }
        }
    }

    @Test
    fun detachedNarrationIsDiscardedWhenServerBookmarkRevisionChanges() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                val original = """{"chapter":0,"item":1,"offset":0,"percent":0,"revision":3,"marks":[]}"""
                val newer = """{"chapter":0,"item":1,"offset":2,"percent":50,"revision":4,"marks":[]}"""
                val text = "One two three four"
                val book = Ebook("example", "Book", Ebook.Format.txt, text.length.toLong())
                fun enqueueReading(reading: String) {
                    server.enqueue(MockResponse().setBody(reading))
                    server.enqueue(MockResponse().setBody(text))
                }
                enqueueReading(original)
                enqueueReading(original)
                enqueueReading(newer)
                val narration = ReaderNarration(this, { error("No speech engine needed") })
                val first = connection.ebooks.openShared(book)
                val at = first.document.words.position(0, 1, 1)
                narration.start(first.document, at, persist = {}, shared = first)
                narration.stop()

                val sameRevision = connection.ebooks.openShared(book)
                assertEquals(at, narration.spotFor(sameRevision.document, sameRevision))
                val fresh = connection.ebooks.openShared(book)
                assertEquals(2, fresh.document.book.position.offset)
                assertNull(narration.spotFor(fresh.document, fresh))
                assertNull(narration.spotFor(sameRevision.document, sameRevision))
                narration.close()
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
