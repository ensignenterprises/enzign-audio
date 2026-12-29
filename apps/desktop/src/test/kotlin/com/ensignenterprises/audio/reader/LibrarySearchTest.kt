package com.ensignenterprises.audio.reader

import androidx.compose.runtime.saveable.SaverScope
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/** Searches the books of this device together with the ones a server shares. */
class LibrarySearchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val shelf = mutableMapOf(
        "lighthouse" to "Chapter 1\nAn old bell was lying in the sand by the lighthouse.",
        "garden" to "Chapter 1\nThe gardener rang a bell. Nobody came to the garden.",
    )
    private val asked = CopyOnWriteArrayList<String>()
    private lateinit var shared: SharedBooks
    private var away = false
    private var metered = false
    private var format = "txt"
    private var afterDownload = {}

    private fun answer(path: String): MockResponse {
        asked += path
        if (away) return MockResponse().setResponseCode(503)
        if ("/content" in path) afterDownload()
        if ("/content" in path) return MockResponse().setBody(shelf.getValue(path.substringAfter("ebooks/").substringBefore('/')))
        val offset = path.substringAfter("offset=").substringBefore('&').toInt()
        // One on each page, so a list that stops after the first page is noticed.
        val items = shelf.entries.drop(offset).take(1).joinToString {
            """{"id":"${it.key}","title":"Shared ${it.key}","format":"$format","sizeBytes":${it.value.length}}"""
        }
        val next = if (offset + 1 < shelf.size) ""","nextOffset":${offset + 1}""" else ""
        return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"items":[$items]$next}""")
    }

    private fun downloads() = asked.count { "/content" in it }

    private fun test(block: suspend (() -> LibrarySearching) -> Unit) = runBlocking {
        val store = DesktopReaderStore(folder.root.toPath().resolve("reader"))
        store.import("The Quiet Harbor.txt", "Chapter 1\nThe lamp room was dark.\nChapter 2\nThe lamp room was bright.".byteInputStream())
        SyntheticHttpsServer().use { server ->
            server.dispatch(object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = answer(request.path!!)
            })
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                shared = SharedBooks({ connection.ebooks }, folder.root.resolve("shared")) { metered }
                block { LibrarySearching(SearchableBooks(store, folder.root.resolve("cache"), shared)) }
            }
        }
    }

    /** What the list shows for a query, once every book was searched. */
    private suspend fun LibrarySearching.ask(text: String): List<String> = withTimeout(10_000) {
        query = text
        val job = this@withTimeout.launch { search() }
        while (finds?.query != text || busy) delay(10)
        delay(50)
        job.cancel()
        finds!!.shown.map { it.book.title }
    }

    @Test
    fun aPhraseIsFoundInWhicheverBookHasIt() = test { open ->
        val search = open()
        search.prepare()
        assertEquals(listOf("The Quiet Harbor"), search.ask("lamp room"))
        val find = search.finds!!.shown.single()
        assertEquals(2, find.hits.size)
        search.load(find)
        assertEquals(listOf("Chapter 1", "Chapter 2"), find.passages!!.map { it.chapter })
        assertEquals("The lamp room was dark.", find.passages!!.first().snippet.text)
        assertEquals(listOf("Shared lighthouse", "Shared garden"), search.ask("bell"))
        assertTrue(search.finds!!.exact)
    }

    @Test
    fun aPhraseRememberedWrongLeadsToTheClosestBook() = test { open ->
        val search = open()
        search.prepare()
        assertEquals("Shared lighthouse", search.ask("an old bell buried in the sand").first())
        assertFalse(search.finds!!.exact)
        assertEquals(emptyList<String>(), search.ask("purple elephants dancing"))
    }

    @Test
    fun aTitleIsFoundToo() = test { open ->
        val search = open()
        search.prepare()
        assertEquals(listOf("The Quiet Harbor"), search.ask("quiet harb"))
        assertTrue(search.finds!!.shown.single().hits.isEmpty())
        assertEquals("the book with the title comes first", listOf("Shared garden"), search.ask("garden").take(1))
    }

    @Test
    fun sharedBooksAreDownloadedOnce() = test { open ->
        open().prepare()
        assertEquals(2, downloads())
        val again = open()
        again.prepare()
        assertEquals(listOf("Shared lighthouse"), again.ask("lighthouse"))
        again.load(again.finds!!.shown.single())
        assertEquals("The text is kept too", 2, downloads())
    }

    @Test
    fun whatIsKeptOfABookGoesWithIt() = test { open ->
        open().prepare()
        val files = folder.root.resolve("shared")
        assertEquals(setOf("garden.txt", "garden.words", "lighthouse.txt", "lighthouse.words"), files.list()!!.toSet())
        shelf.remove("garden")
        open().prepare()
        assertEquals(setOf("lighthouse.txt", "lighthouse.words"), files.list()!!.toSet())
    }

    @Test
    fun mobileDataIsOnlyUsedWhenAllowed() = test { open ->
        metered = true
        val search = open()
        search.prepare()
        assertEquals(0, downloads())
        assertEquals(listOf("Shared lighthouse", "Shared garden"), search.waiting.map { it.title })
        assertEquals("the books on the device are searched", listOf("The Quiet Harbor"), search.ask("lamp"))
        search.useMobileData()
        search.prepare()
        assertEquals(2, downloads())
        assertTrue(search.waiting.isEmpty())
    }

    @Test
    fun leavingTheWifiStopsTheOtherDownloads() = test { open ->
        afterDownload = { metered = true }
        val search = open()
        search.prepare()
        assertEquals(1, downloads())
        assertEquals(listOf("Shared garden"), search.waiting.map { it.title })
        assertEquals("a book that waits is found by its title", listOf("Shared garden"), search.ask("garden"))
    }

    @Test
    fun aTextTheSystemDeletedIsNotDownloadedForAList() = test { open ->
        open().prepare()
        metered = true
        folder.root.resolve("shared/lighthouse.txt").delete()
        val search = open()
        search.prepare()
        assertEquals(listOf("Shared lighthouse"), search.waiting.map { it.title })
        assertEquals(listOf("Shared lighthouse"), search.ask("lighthouse"))
        search.load(search.finds!!.shown.single())
        assertEquals(2, downloads())
    }

    @Test
    fun aDamagedBookDoesNotKeepTheOthersFromBeingSearched() = test { open ->
        format = "epub"
        val search = open()
        search.prepare()
        assertFalse(search.unreachable)
        assertEquals("both were tried", 2, downloads())
        assertEquals(2, search.unreadable)
        assertEquals("their titles are still found", listOf("Shared garden"), search.ask("garden"))
        format = "pdf"
        folder.root.resolve("shared").deleteRecursively()
        search.prepare()
        assertFalse(search.unreachable)
        assertEquals(4, downloads())
    }

    @Test
    fun aWholeWordComesBeforePartOfAnother() = test { open ->
        shelf["lighthouse"] = "Chapter 1\nA book of cartography."
        shelf["garden"] = "Chapter 1\nA book of art."
        val search = open()
        search.prepare()
        assertEquals(listOf("Shared garden"), search.ask("art"))
        assertEquals(listOf("Shared lighthouse"), search.ask("graphy"))
    }

    @Test
    fun nothingIsKeptOnceTheServerWasRemoved() = test { open ->
        val files = folder.root.resolve("shared")
        afterDownload = {
            shared.close()
            files.deleteRecursively()
        }
        open().prepare()
        assertFalse(files.exists())
    }

    @Test
    fun theOpenBookSurvivesARotation() {
        val book = ShelfBook("Shared garden", 5, shared = Ebook("garden", "Shared garden", Ebook.Format.epub, 5))
        listOf(
            book to Sought("bell", ReaderFind(3, 1)),
            ShelfBook("Mine", 7, local = 4) to Sought(null, null),
            null,
        ).forEach { found ->
            val saved = with(foundSaver) { SaverScope { true }.save(found) }
            assertEquals(found, saved?.let(foundSaver::restore))
        }
    }

    @Test
    fun withoutTheServerTheDeviceIsSearched() = test { open ->
        away = true
        val search = open()
        search.prepare()
        assertTrue(search.unreachable)
        assertEquals(listOf("The Quiet Harbor"), search.ask("lamp"))
        away = false
        search.tryAgain()
        search.prepare()
        assertFalse(search.unreachable)
        assertEquals(listOf("Shared lighthouse"), search.ask("lighthouse"))
    }

    @Test
    fun aBookWithoutTextIsCountedAndNotDownloadedAgain() = test { open ->
        shelf["scan"] = " "
        val search = open()
        search.prepare()
        assertEquals(1, search.unreadable)
        val before = downloads()
        val again = open()
        again.prepare()
        assertEquals(1, again.unreadable)
        assertEquals(before, downloads())
    }
}
