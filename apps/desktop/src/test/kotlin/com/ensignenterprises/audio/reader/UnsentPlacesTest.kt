package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.platform.DesktopPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnsentPlacesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val unsent by lazy { UnsentPlaces(DesktopPreferences(folder.root.toPath().resolve("preferences.properties"))) }
    private val book = Ebook("first-id", "Test Book", Ebook.Format.txt, 4)

    private fun place(revision: Int, chapter: Int, percent: Int = chapter * 10, marks: List<EbookMark> = emptyList()) =
        EbookReading(revision, chapter, 1, 0, percent, marks)

    private fun json(place: EbookReading) =
        """{"revision":${place.revision},"chapter":${place.chapter},"item":${place.item},"offset":0,"percent":${place.percent},"marks":[]}"""

    private fun withServer(test: suspend (SyntheticHttpsServer, DeviceConnection) -> Unit) = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { test(server, it) }
        }
    }

    @Test
    fun aPlaceTheServerMissedIsThereWhenTheBookOpensAgain() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(runCatching { reading.save { it.copy(chapter = 6, percent = 60) } }.isFailure)

        // The reader closed, and the file was copied again in the meantime.
        val copied = book.copy(id = "second-id")
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 6))))
        server.enqueue(MockResponse().setBody("Book"))
        val reopened = connection.ebooks.openShared(copied, unsent)
        assertEquals(3, reopened.revision)
        assertEquals(60, reopened.document.book.position.percent)
        repeat(4) { server.request() }
        val sent = server.request()
        assertTrue(sent.path.orEmpty().endsWith("/me/ebooks/second-id"))
        assertTrue(sent.body.readUtf8().contains("\"chapter\":6"))
        assertNull(unsent[copied])
    }

    @Test
    fun aLostAnswerIsNotAConflict() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        // The server took chapter 2, but its answer was lost.
        server.enqueue(MockResponse().setResponseCode(504))
        assertTrue(runCatching { reading.save { it.copy(chapter = 2, percent = 20) } }.isFailure)
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))))
        server.enqueue(MockResponse().setBody(json(place(4, chapter = 3))))
        assertEquals(4, reading.save { it.copy(chapter = 3, percent = 30) }.revision)
        assertNull(unsent[book])
    }

    @Test
    fun aRealConflictKeepsThePlaceForReopening() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(9, chapter = 4))))
        assertTrue(runCatching { reading.save { it.copy(chapter = 6, percent = 60) } }.isFailure)
        assertNotNull(unsent[book])
    }

    @Test
    fun theFurthestPlaceWinsWithTheHighlightsOfBoth() {
        val here = place(2, chapter = 6, marks = listOf(EbookMark(5, 1, "Here")))
        val there = place(4, chapter = 2, marks = listOf(EbookMark(1, 1, "There")))
        val merged = resolvePlace(here, there)
        assertEquals(6, merged.chapter)
        assertEquals(4, merged.revision)
        assertEquals(listOf("There", "Here"), merged.marks.map(EbookMark::note))
        // A device left open on an early page can't pull the place back.
        assertEquals(6, resolvePlace(place(2, chapter = 2), place(4, chapter = 6)).chapter)
        // Going back on purpose counts when nothing else changed.
        assertEquals(1, resolvePlace(place(4, chapter = 1), place(4, chapter = 6)).chapter)
    }
}
