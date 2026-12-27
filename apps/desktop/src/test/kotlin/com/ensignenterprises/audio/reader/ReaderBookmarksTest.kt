package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.platform.DesktopPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderBookmarksTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val preferences by lazy { DesktopPreferences(folder.root.toPath().resolve("preferences.properties")) }
    private val unsent by lazy { UnsentPlaces(preferences) }
    private val device get() = unsent.device
    private val book = Ebook("first-id", "Test Book", Ebook.Format.txt, 4)

    private fun mark(chapter: Int) = EbookBookmark(chapter, 1, 2)

    private fun answer(revision: Int, bookmarks: String?) = MockResponse().setBody(
        """{"revision":$revision,"chapter":1,"item":1,"offset":0,"percent":10,"marks":[]""" +
            (bookmarks?.let { ""","bookmarks":$it}""" } ?: "}"),
    )

    @Test
    fun bookmarksWaitOnTheDeviceUntilTheServerKnowsThem() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                server.enqueue(answer(2, null))
                server.enqueue(MockResponse().setBody("Book"))
                val old = connection.ebooks.openShared(book, unsent)
                old.edit { old.bookmark(it, listOf(mark(1))) }
                assertEquals(2, old.send().revision)
                assertNull("nothing to send to an older server", old.place.bookmarks)

                // The file was copied again and the server updated, and another device added one.
                server.enqueue(answer(4, """[{"chapter":7,"item":1,"offset":2}]"""))
                server.enqueue(MockResponse().setBody("Book"))
                val updated = connection.ebooks.openShared(book.copy(id = "second-id"), unsent)
                assertEquals(setOf(mark(1), mark(7)), updated.bookmarks.toSet())
                assertTrue(device[book.bookmarksKey].isEmpty())
                assertEquals("kept until the server has them", updated.bookmarks, unsent[book]?.place?.bookmarks)
                server.enqueue(answer(5, "[]"))
                updated.send()
                repeat(4) { server.request() }
                assertTrue(server.request().body.readUtf8().contains(""""bookmarks":[{"chapter":7"""))
                assertNull(unsent[book])
            }
        }
    }

    @Test
    fun aRemovedBookmarkStaysRemovedAfterALostAnswer() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                server.enqueue(answer(2, "[]"))
                server.enqueue(MockResponse().setBody("Book"))
                val reading = connection.ebooks.openShared(book, unsent)
                // The server took it, but the answer was lost. Then it was removed without a connection.
                repeat(2) { server.enqueue(MockResponse().setResponseCode(504)) }
                runCatching { reading.save { reading.bookmark(it, listOf(mark(1))) } }
                runCatching { reading.save { reading.bookmark(it, emptyList()) } }
                // Another device read on with it.
                val there = EbookReading(4, 5, 1, 0, 50, emptyList(), listOf(mark(1), mark(6)))
                assertEquals(listOf(mark(6)), unsent[book]!!.resolve(there).bookmarks)
            }
        }
    }

    @Test
    fun aServerThatWentBackLeavesTheBookmarksHere() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                server.enqueue(answer(2, "[]"))
                server.enqueue(MockResponse().setBody("Book"))
                val reading = connection.ebooks.openShared(book, unsent)
                server.enqueue(MockResponse().setResponseCode(503))
                runCatching { reading.save { reading.bookmark(it, listOf(mark(1))) } }
                repeat(2) { server.enqueue(answer(2, null)) }
                server.enqueue(MockResponse().setBody("Book"))
                assertEquals(listOf(mark(1)), connection.ebooks.openShared(book, unsent).bookmarks)
                assertEquals(listOf(mark(1)), device[book.bookmarksKey])
            }
        }
    }

    @Test
    fun aBookmarkAddedAgainStays() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                server.enqueue(answer(2, """[{"chapter":1,"item":1,"offset":2}]"""))
                server.enqueue(MockResponse().setBody("Book"))
                val reading = connection.ebooks.openShared(book, unsent)
                // The server took the removal, but the answer was lost.
                repeat(2) { server.enqueue(MockResponse().setResponseCode(504)) }
                runCatching { reading.save { reading.bookmark(it, emptyList()) } }
                runCatching { reading.save { reading.bookmark(it, listOf(mark(1))) } }
                val there = EbookReading(4, 5, 1, 0, 50, emptyList(), emptyList())
                assertEquals(listOf(mark(1)), unsent[book]!!.resolve(there).bookmarks)
            }
        }
    }

    @Test
    fun aRemovalReachesTheDeviceCopyOfAServerThatWentBack() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                device[book.bookmarksKey] = listOf(mark(9))
                val place = EbookReading(2, 1, 1, 0, 10, emptyList(), emptyList())
                unsent.keep(book, KeptPlace(place, place.copy(bookmarks = listOf(mark(1)))))
                // It still had bookmarks for the question, and no more for the save.
                server.enqueue(answer(2, "[]"))
                server.enqueue(answer(3, null))
                connection.ebooks.settledPlace(book, unsent)
                assertEquals(listOf(mark(9), mark(1)), device[book.bookmarksKey])

                unsent.keep(book, KeptPlace(place.copy(bookmarks = listOf(mark(1))), place, gone = listOf(mark(1))))
                server.enqueue(answer(2, null))
                server.enqueue(answer(3, null))
                connection.ebooks.settledPlace(book, unsent)
                assertEquals(listOf(mark(9)), device[book.bookmarksKey])
            }
        }
    }

    @Test
    fun whatTwoDevicesAddOverTheLimitWaitsOnTheDevice() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                val old = List(MAX_BOOKMARKS - 1, ::mark)
                val base = EbookReading(2, 1, 1, 0, 10, emptyList(), old)
                unsent.keep(book, KeptPlace(base, base.copy(bookmarks = old + mark(500)), added = listOf(mark(500))))
                val there = (old + mark(600)).map { """{"chapter":${it.chapter},"item":1,"offset":2}""" }.toString()
                repeat(2) { server.enqueue(answer(3 + it, there)) }
                val settled = connection.ebooks.settledPlace(book, unsent)
                assertTrue(mark(600) in settled.bookmarks!!)
                assertEquals(listOf(mark(500)), device[book.bookmarksKey])
            }
        }
    }

    @Test
    fun bookmarksThatDoNotFitWaitOnTheDevice() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                device[book.bookmarksKey] = listOf(mark(500), mark(501))
                val full = List(MAX_BOOKMARKS - 1) { """{"chapter":$it,"item":1,"offset":2}""" }
                server.enqueue(answer(2, full.toString()))
                server.enqueue(MockResponse().setBody("Book"))
                val reading = connection.ebooks.openShared(book, unsent)
                assertTrue(mark(500) in reading.bookmarks)
                assertEquals(listOf(mark(501)), device[book.bookmarksKey])
            }
        }
    }

    @Test
    fun afterAVoiceJumpedAlongItsPlaceIsTheOneToKeep() {
        val look = ReaderLookAround()
        val first = ReaderPosition(0, 1)
        val voice = ReaderPosition(4, 2)
        look.jump(first, 400, speaking = true, now = 0)
        assertEquals(first, look.home)
        look.jump(voice, 900, speaking = false, now = 0)
        assertEquals(voice, look.home)
        look.jump(ReaderPosition(9, 0), 100, speaking = false, now = 0)
        assertEquals(voice, look.home)
    }

    @Test
    fun onlyWhatEachDeviceChangedIsMerged() {
        fun place(revision: Int, vararg chapters: Int) =
            EbookReading(revision, 1, 1, 0, 10, emptyList(), chapters.map(::mark))
        val kept = KeptPlace(place(2, 1, 2, 3), place(2, 1, 3, 4))
        assertEquals(setOf(mark(1), mark(4), mark(5)), kept.resolve(place(6, 1, 2, 5)).bookmarks?.toSet())
        assertNull(kept.resolve(place(6).copy(bookmarks = null)).bookmarks)

        val before = place(2).copy(bookmarks = null)
        assertEquals(listOf(mark(9)), KeptPlace(before, before).resolve(place(3, 9)).bookmarks)
        assertTrue(before.samePlace(place(2)))
        assertEquals(before.fingerprint, place(2).fingerprint)
        assertFalse(place(2, 1).samePlace(place(2)))
    }

    @Test
    fun aFullListTakesNoMore() {
        val full = List(MAX_BOOKMARKS) { EbookBookmark(7, it, 0) }
        val page = ReaderSpan(ReaderPosition(1, 1), ReaderPosition(1, 3, 5))
        assertEquals(full, full.toggled(page, page.top))
        assertEquals(MAX_BOOKMARKS - 1, full.toggled(ReaderSpan(ReaderPosition(7, 4), ReaderPosition(7, 4, 9)), page.top).size)
    }

    @Test
    fun aBookmarkPastTheEndOfThisCopyCanBeRemoved() {
        val words = ReaderWordIndex(readerChapters("Chapter 1\nOne two three."))
        val end = ReaderSpan(ReaderPosition(0, 1, 0), ReaderPosition(0, 1, 2))
        val longer = listOf(EbookBookmark(40, 8, 3))
        assertEquals(emptyList<EbookBookmark>(), longer.toggled(end, end.top, words::position))
    }

    @Test
    fun aRemovalFoundAfterALostAnswerReachesTheDeviceCopy() = runBlocking {
        SyntheticHttpsServer().use { server ->
            DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                server.enqueue(answer(2, """[{"chapter":1,"item":1,"offset":2}]"""))
                server.enqueue(MockResponse().setBody("Book"))
                val reading = connection.ebooks.openShared(book, unsent)
                // The server went back a version, which copies the bookmarks to the device.
                server.enqueue(answer(3, null))
                reading.save { it.copy(offset = 1) }
                assertEquals(listOf(mark(1)), device[book.bookmarksKey])
                server.enqueue(MockResponse().setResponseCode(504))
                runCatching { reading.save { reading.bookmark(it, emptyList()).copy(offset = 0) } }
                server.enqueue(MockResponse().setResponseCode(409))
                server.enqueue(answer(4, null))
                reading.send()
                assertTrue(device[book.bookmarksKey].isEmpty())
            }
        }
    }

    @Test
    fun lookingAroundEndsOnlyOnceItIsReading() {
        val home = ReaderPosition(0, 1, 2, 3)

        fun after(seconds: Int, words: Int) = ReaderLookAround().also {
            it.jump(home, 500, speaking = false, now = 1_000)
            it.moved(500 + words, 100, 1_000 + seconds * 1000L)
        }
        assertEquals("skimming", home, after(5, 900).home)
        assertEquals("stayed on the page", home, after(300, 20).home)
        assertNull("read a few pages", after(40, 280).home)
        assertNull("read one page slowly", after(90, 90).home)
    }

    @Test
    fun everyWordOfTheBookHasItsPlace() {
        val words = ReaderWordIndex(readerChapters("Chapter 1\nOne two three four.\n\nFive six.\nChapter 2\nSeven eight nine."))
        (0 until words.total).forEach { assertEquals(it, words.wordNumber(words.positionOf(it))) }
        assertEquals(words.position(0, 3), words.positionOf(6))
        assertEquals(words.position(0, 0), words.positionOf(-5))
        assertEquals(words.position(1, 1, 2), words.positionOf(999))
    }
}
