package com.ensignenterprises.audio.uploads

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UploadsTest {
    @get:Rule val temporary = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val library = FakeLibrary()
    private val access = FakeAccess()
    private var free = Long.MAX_VALUE
    private val list get() = File(temporary.root, "adding.json")

    @After
    fun stop() = scopes.forEach { it.cancel() }

    /** The app's queue after a start. Everything runs at once on this thread. */
    private fun open(access: ImportAccess = this.access): Uploads {
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined).also { scopes += it }
        val sender = ChunkSender(library, io = Dispatchers.Unconfined)
        val uploads = Uploads(library, FakeLibrary.noScans, scope, onDevice = true, sender = sender)
        uploads.resume(SavedImports(list, access, Dispatchers.Unconfined) { free })
        return uploads
    }

    private fun songs(count: Int) = AudioPick((1..count).map { FakeFile("$it.mp3") })

    @Test
    fun aFolderAddsItsMusicInOrderAndLeavesTheRest() {
        val uploads = open()
        val files =
            listOf(
                FakeFile("2.mp3", listOf("Music", "Album")),
                FakeFile("cover.jpg", listOf("Music", "Album")),
                FakeFile("._1.mp3", listOf("Music", "Album")),
                FakeFile("1.mp3", listOf("Music", "Album")),
            )
        assertTrue(uploads.add(AudioPick(files, "tree"), FakeLibrary.MUSIC))
        assertEquals(listOf("My music/Music/Album/1.mp3", "My music/Music/Album/2.mp3"), library.stored)
        assertEquals(UploadCounts(total = 2, added = 2), uploads.counts)

        assertFalse(uploads.add(AudioPick(files.subList(1, 2), "tree"), FakeLibrary.MUSIC))
        // Files chosen by hand say why they weren't added.
        assertTrue(uploads.add(AudioPick(files.subList(1, 2)), FakeLibrary.MUSIC))
        assertEquals(UploadState.Refused, uploads.items.last().state)
    }

    @Test
    fun addingAFolderAgainOnlyAddsWhatIsNew() {
        val uploads = open()
        uploads.add(songs(2), FakeLibrary.MUSIC)
        uploads.clearFinished()
        val shelves = uploads.changes
        uploads.add(songs(2), FakeLibrary.MUSIC)
        assertEquals(UploadCounts(total = 2, existing = 2), uploads.counts)
        assertEquals("2 already in your library", uploadSummary(uploads.counts, true))
        assertEquals(shelves, uploads.changes)
        uploads.add(songs(3), FakeLibrary.MUSIC)
        assertEquals("1 added · 4 already in your library", uploadSummary(uploads.counts, true))
    }

    @Test
    fun goesOnAfterTheAppWasClosed() {
        library.gate = CompletableDeferred()
        val first = open()
        first.add(songs(3), FakeLibrary.MUSIC)
        assertEquals("Adding 1 of 3", uploadSummary(first.counts, true))
        assertEquals(listOf("1.mp3", "2.mp3", "3.mp3"), list.savedNames())
        scopes.single().cancel()

        library.gate = null
        val second = open(FakeAccess(gone = setOf("2.mp3")))
        assertEquals(listOf("My music/1.mp3", "My music/3.mp3"), library.stored)
        assertEquals(UploadCounts(total = 3, added = 2, failed = 1), second.counts)
        assertFalse(list.exists())
        assertEquals(0, open().counts.total)
    }

    @Test
    fun stoppingLeavesOutTheRestForGood() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val uploads = open()
            uploads.add(songs(1), FakeLibrary.MUSIC)
            library.gate = gate
            uploads.add(AudioPick(listOf(FakeFile("a.mp3"), FakeFile("b.mp3"))), FakeLibrary.MUSIC)
            uploads.stop()
            assertEquals(listOf("My music/a.mp3"), library.canceled)
            assertEquals(UploadCounts(total = 1, added = 1), uploads.counts)
            assertFalse(list.exists())

            library.gate = null
            uploads.add(AudioPick(listOf(FakeFile("c.mp3"))), FakeLibrary.MUSIC)
            assertEquals(listOf("My music/1.mp3", "My music/c.mp3"), library.stored)
        }

    @Test
    fun waitsForFreeSpace() {
        free = 1_000
        val uploads = open()
        uploads.add(songs(2), FakeLibrary.MUSIC)
        assertTrue(uploads.noSpace && uploads.counts.busy)
        assertEquals(emptyList<String>(), library.stored)
        assertEquals(2, list.savedNames().size)
        free = Long.MAX_VALUE
        uploads.start()
        assertEquals(2, library.stored.size)
        assertFalse(uploads.noSpace || list.exists())
    }

    @Test
    fun savesOnlyFilesThatStayReadable() {
        library.gate = CompletableDeferred()
        val limited = FakeAccess(limit = 1)
        val files = listOf(FakeFile("x.mp3", reference = null), FakeFile("y.mp3"), FakeFile("z.mp3"))
        open(limited).add(AudioPick(files), FakeLibrary.MUSIC)
        assertEquals(listOf("y.mp3"), list.savedNames())
        assertEquals(1, limited.released) // At the start, when nothing was left to add.
    }

    @Test
    fun aDamagedListIsIgnored() {
        list.writeText("""{"files":[{"name":"1.mp3"}]}""")
        assertEquals(0, open().counts.total)
        list.writeText("not json")
        assertEquals(0, open().counts.total)
    }
}
