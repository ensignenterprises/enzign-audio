package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.platform.DesktopPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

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

        server.enqueue(MockResponse().setBody(json(place(9, chapter = 4))))
        server.enqueue(MockResponse().setBody(json(place(10, chapter = 6))))
        assertEquals(6, connection.ebooks.settledPlace(book, unsent).chapter)
        assertNull(unsent[book])
    }

    @Test
    fun theShelfAndTheOpenedBookCanSendTheSamePlace() = withServer { server, connection ->
        unsent.keep(book, KeptPlace(place(2, chapter = 1), place(2, chapter = 6)))
        // The shelf sent it first: the book's own try is refused, and then finds it there.
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 6))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        assertEquals(3, reading.revision)

        // The same while the book is already open and its save is on the way.
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(4, chapter = 7))))
        assertEquals(4, reading.save { it.copy(chapter = 7, percent = 70) }.revision)
        assertNull(unsent[book])
    }

    @Test
    fun aSecondLostAnswerIsNotAConflictEither() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setResponseCode(504))
        runCatching { reading.save { it.copy(chapter = 2, percent = 20) } }
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))))
        server.enqueue(MockResponse().setResponseCode(504))
        runCatching { reading.save { it.copy(chapter = 3, percent = 30) } }
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(4, chapter = 3))))
        server.enqueue(MockResponse().setBody(json(place(5, chapter = 4))))
        assertEquals(5, reading.save { it.copy(chapter = 4, percent = 40) }.revision)
    }

    @Test
    fun aNewPlaceIsKeptWhileAnEarlierSaveWaits() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setBody(json(place(4, chapter = 6))))
        coroutineScope {
            val slow = launch { reading.save { it.copy(chapter = 2, percent = 20) } }
            repeat(3) { withContext(Dispatchers.IO) { server.request() } }
            assertTrue(slow.isActive)
            reading.edit { it.copy(chapter = 6, percent = 60) }
            assertEquals(6, unsent[book]?.place?.chapter)
        }
        // The first save's turn also sends what came after it.
        assertEquals(4, reading.revision)
        assertTrue(server.request().body.readUtf8().contains("\"chapter\":6"))
        assertNull(unsent[book])
    }

    @Test
    fun undoingAnUnsentHighlightStaysUndone() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        repeat(2) { server.enqueue(MockResponse().setResponseCode(503)) }
        runCatching { reading.save { it.copy(marks = listOf(EbookMark(1, 1, "Added"))) } }
        runCatching { reading.save { it.copy(marks = emptyList()) } }
        assertEquals(emptyList<EbookMark>(), unsent[book]?.place?.marks)

        // The server had nothing of it, so there is nothing left to send.
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        assertEquals(emptyList<EbookMark>(), connection.ebooks.settledPlace(book, unsent).marks)
        assertNull(unsent[book])
    }

    @Test
    fun aLateAnswerDoesNotUndoGoingBack() = withServer { server, connection ->
        unsent.keep(book, KeptPlace(place(6, chapter = 7), place(6, chapter = 1)))
        // The shelf asked before the open book saved revision 6.
        server.enqueue(MockResponse().setBody(json(place(5, chapter = 5))))
        server.enqueue(MockResponse().setBody(json(place(6, chapter = 7))))
        server.enqueue(MockResponse().setBody(json(place(7, chapter = 1))))
        assertEquals(1, connection.ebooks.settledPlace(book, unsent).chapter)
        assertNull(unsent[book])
    }

    @Test
    fun aClosedReaderLeavesTheReopenedOneAlone() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val closed = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        coroutineScope {
            launch { closed.save { it.copy(chapter = 2, percent = 20) } }
            repeat(3) { withContext(Dispatchers.IO) { server.request() } }
            closed.edit { it.copy(chapter = 3, percent = 30) }
            // Opened again in the meantime, and read on.
            unsent.keep(book, KeptPlace(place(2, chapter = 1), place(2, chapter = 5)))
        }
        assertEquals(5, unsent[book]?.place?.chapter)
    }

    @Test
    fun aLateAnswerToAClosedReaderBringsNothingBack() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val closed = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(5, chapter = 1))))
        coroutineScope {
            launch { runCatching { closed.save { it.copy(chapter = 2, percent = 20) } } }
            repeat(3) { withContext(Dispatchers.IO) { server.request() } }
            closed.edit { it.copy(chapter = 6, percent = 60) }
            // The reopened book sent chapter 6, went back to chapter 1 and sent that too.
            unsent.forget(book, place(2, chapter = 6))
        }
        assertNull(unsent[book])
    }

    @Test
    fun anUndoneChangeThatAnotherSaveSentIsUndoneThereToo() = withServer { server, connection ->
        server.enqueue(MockResponse().setBody(json(place(2, chapter = 1))))
        server.enqueue(MockResponse().setBody("Book"))
        val reading = connection.ebooks.openShared(book, unsent)
        server.enqueue(MockResponse().setBody(json(place(3, chapter = 2))).setHeadersDelay(500, TimeUnit.MILLISECONDS))
        // Meanwhile the shelf sent chapter 6.
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody(json(place(4, chapter = 6))))
        server.enqueue(MockResponse().setBody(json(place(5, chapter = 2))))
        coroutineScope {
            launch { reading.save { it.copy(chapter = 2, percent = 20) } }
            repeat(3) { withContext(Dispatchers.IO) { server.request() } }
            reading.edit { it.copy(chapter = 6, percent = 60) }
            reading.edit { it.copy(chapter = 2, percent = 20) }
        }
        assertEquals(5, reading.revision)
        assertEquals(2, reading.place.chapter)
        assertNull(unsent[book])
    }

    @Test
    fun editsAfterALostAnswerSurviveARestart() {
        val note = EbookMark(5, 1, "Before")
        val removed = EbookMark(4, 1, "")
        val base = place(5, chapter = 5, marks = listOf(note, removed))
        val turned = base.copy(chapter = 6, percent = 60)
        // The server took the page turn. The reader then edited, removed and went back.
        val edited = place(5, chapter = 1, marks = listOf(note.copy(note = "After")))
        val kept = KeptPlace(base, edited, listOf(turned.fingerprint, edited.fingerprint))
        assertEquals(edited.copy(revision = 6), kept.resolve(turned.copy(revision = 6)))
    }

    @Test
    fun onlyWhatEachDeviceChangedIsMerged() {
        val base = place(2, chapter = 3, marks = listOf(EbookMark(1, 1, "Old"), EbookMark(2, 1, "Gone"), EbookMark(3, 1, "Both")))
        val here = place(2, chapter = 6, marks = listOf(EbookMark(1, 1, "New"), EbookMark(3, 1, "Mine"), EbookMark(5, 1, "Here")))
        val there = base.copy(revision = 4, marks = base.marks.dropLast(1) + EbookMark(3, 1, "Theirs") + EbookMark(4, 1, "There"))
        val merged = KeptPlace(base, here).resolve(there)
        assertEquals(6, merged.chapter)
        assertEquals(4, merged.revision)
        assertEquals(setOf("New", "Mine\nTheirs", "There", "Here"), merged.marks.map(EbookMark::note).toSet())

        val start = place(2, chapter = 3)
        fun resolved(here: Int, there: Int) = KeptPlace(start, place(2, here)).resolve(place(4, there)).chapter
        // A device left open on an early page can't pull the place back.
        assertEquals(6, resolved(here = 2, there = 6))
        assertEquals(6, resolved(here = 6, there = 2))
        // Going back on purpose counts when the other device didn't move.
        assertEquals(1, resolved(here = 1, there = 3))
        assertEquals(1, resolved(here = 3, there = 1))
    }
}
