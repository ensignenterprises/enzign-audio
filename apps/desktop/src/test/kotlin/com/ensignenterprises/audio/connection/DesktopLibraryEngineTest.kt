package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.uploads.ChunkSender
import com.ensignenterprises.audio.uploads.UploadAccess
import com.ensignenterprises.audio.uploads.UploadCounts
import com.ensignenterprises.audio.uploads.UploadSource
import com.ensignenterprises.audio.uploads.Uploads
import com.ensignenterprises.audio.uploads.audioFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Runs the real engine through the same client the app uses. */
class DesktopLibraryEngineTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun addsPlaysAndDeletesASongWithoutAServer() = runBlocking {
        val engine = DesktopLibraryEngine(temporary.root.toPath().resolve("library"))
        val song = File(System.getProperty("enzign.fixture.wav"))
        try {
            connect(engine).use { connection ->
                val policy = connection.uploads.getUploadPolicy()
                val music = policy.folders.single { it.kind == LibraryKind.music }
                val request = UploadRequest(music.rootId, "Synthetic song.wav", song.length(), "My music")
                ChunkSender(connection.uploads).send(FileSource(song), request, policy.chunkBytes) {}
                val album = withTimeout(10_000) {
                    var found = connection.library.listLibraryAlbums().items
                    while (found.isEmpty()) {
                        delay(20)
                        found = connection.library.listLibraryAlbums().items
                    }
                    found.single()
                }
                val track = connection.library.getLibraryAlbum(album.id).tracks.single()
                assertEquals("Synthetic song", track.title)
                val url = connection.server.mediaUrl(track.mediaUrl)
                val bytes = connection.client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { requireNotNull(it.body).bytes() }
                assertArrayEquals(song.readBytes(), bytes)

                connection.library.deleteLibraryTrack(track.id)
                assertEquals(0, connection.library.listLibraryAlbums().items.size)
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun aFolderAddedTwiceIsStoredOnce() = runBlocking {
        val engine = DesktopLibraryEngine(temporary.root.toPath().resolve("library"))
        val song = File(System.getProperty("enzign.fixture.wav"))
        val album = temporary.newFolder("Chosen", "Album")
        song.copyTo(File(album, "One.wav"))
        // The same length, and one different sample.
        File(album, "Two.wav").writeBytes(song.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
        File(album, "cover.jpg").writeText("synthetic")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        try {
            connect(engine).use { connection ->
                suspend fun add() = withContext(scope.coroutineContext) {
                    val uploads = Uploads(connection.uploads, connection.library, scope, onDevice = true)
                    uploads.refresh()
                    val music = (uploads.access as UploadAccess.Ready).policy.folders.single { it.kind == LibraryKind.music }
                    uploads.add(music.rootId) { audioFolder(File(temporary.root, "Chosen")) }
                    withTimeout(20_000) { while (uploads.counts.total == 0 || uploads.counts.busy) delay(20) }
                    uploads.counts
                }
                assertEquals(UploadCounts(total = 2, added = 2), add())
                assertEquals(UploadCounts(total = 2, existing = 2), add())
            }
            val music = File(temporary.root, "library/library/Music")
            val stored = music.walk().filter { it.isFile }.map { it.relativeTo(music).invariantSeparatorsPath }
            assertEquals(setOf("My music/Chosen/Album/One.wav", "My music/Chosen/Album/Two.wav"), stored.toSet())
        } finally {
            scope.cancel()
            engine.close()
        }
    }

    @Test
    fun reopensWithANewCredentialAndDeletesItsFiles() {
        val folder = temporary.root.toPath().resolve("library")
        val engine = DesktopLibraryEngine(folder)
        val first = engine.open()
        assertEquals(first, engine.open())
        engine.close()
        val second = engine.open()
        assertEquals(first.pin, second.pin)
        assertNotEquals(first.credential, second.credential)
        engine.deleteLibrary()
        assertEquals(emptyList<String>(), temporary.root.list().orEmpty().toList())
    }

    @Test
    fun finishesADeletionTheAppWasClosedDuring() {
        val folder = temporary.root.toPath().resolve("library")
        val left = temporary.newFolder("library-deleted").resolve("song.mp3").apply { writeText("synthetic") }
        val engine = DesktopLibraryEngine(folder)
        engine.sweep()
        assertFalse(left.exists())
        engine.open()
        engine.deleteLibrary()
        assertEquals(emptyList<String>(), temporary.root.list().orEmpty().toList())
    }

    @Test(expected = IOException::class)
    fun reportsAnEngineThatCannotStart() {
        // A file where the library folder should be.
        val blocked = temporary.newFile("blocked").toPath().resolve("library")
        DesktopLibraryEngine(blocked).open()
    }

    private fun connect(engine: LocalEngine) =
        DeviceConnection(PairingRecord(lan = engine.open(), onDeviceId = "test"), NoTunnels) {}

    private class FileSource(private val file: File) : UploadSource {
        override val name: String = file.name
        override val size = file.length()

        override fun open(offset: Long) = file.inputStream().also { it.skipNBytes(offset) }
    }
}
