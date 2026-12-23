package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.uploads.ChunkSender
import com.ensignenterprises.audio.uploads.UploadSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
