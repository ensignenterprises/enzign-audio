package com.ensignenterprises.audio.connection

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.playback.playbackEngine
import com.ensignenterprises.audio.uploads.ChunkSender
import com.ensignenterprises.audio.uploads.UploadSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs the real Go engine inside the app and plays what it imported. */
@OptIn(UnstableApi::class)
class OnDeviceLibraryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = AndroidLibraryEngine(instrumentation.targetContext)

    @After
    fun deleteLibrary() = engine.deleteLibrary()

    @Test
    fun playsEveryFormatItImportsAndKeepsThemAcrossARestart() =
        runBlocking {
            val songs = listOf("tagged.mp3", "tagged.m4a", "tagged.flac", "tagged.ogg", "tagged.wav")
            connect().use { connection ->
                songs.forEach { add(connection, LibraryKind.music, it) }
                add(connection, LibraryKind.spoken, "chapters.m4b")
                val tracks = tracks(connection, songs.size)
                assertEquals(setOf("mp3", "aac", "flac", "opus", "pcm_s16le"), tracks.map { it.codec }.toSet())
                tracks.forEach { play(connection, it) }
                val book =
                    connection.library
                        .listLibraryBooks()
                        .items
                        .single()
                val part =
                    connection.library
                        .getLibraryBook(book.id)
                        .parts
                        .single()
                assertEquals(listOf("First Light", "夜明け"), part.chapters.map { it.title })
                play(connection, part)
            }
            engine.close()
            connect().use { connection -> play(connection, tracks(connection, songs.size).first()) }
        }

    private fun connect() = DeviceConnection(PairingRecord(lan = engine.open(), onDeviceId = "test"), NoTunnel) {}

    private suspend fun add(
        connection: DeviceConnection,
        kind: LibraryKind,
        asset: String,
    ) {
        val policy = connection.uploads.getUploadPolicy()
        val folder = policy.folders.single { it.kind == kind }
        val source = AssetSource(asset)
        val request = UploadRequest(folder.rootId, asset, source.size, "Device test")
        ChunkSender(connection.uploads).send(source, request, policy.chunkBytes) {}
    }

    private suspend fun tracks(
        connection: DeviceConnection,
        count: Int,
    ): List<LibraryTrack> =
        withTimeout(20_000) {
            var found = emptyList<LibraryTrack>()
            var books = 0
            while (found.size < count || books == 0) {
                delay(50)
                val albums = connection.library.listLibraryAlbums().items
                found = albums.flatMap { connection.library.getLibraryAlbum(it.id).tracks }
                val shelf = connection.library.listLibraryBooks()
                books = shelf.items.size
            }
            found
        }

    private fun play(
        connection: DeviceConnection,
        track: LibraryTrack,
    ) {
        val playing = CountDownLatch(1)
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = playbackEngine(instrumentation.targetContext, connection)
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            player.addListener(
                object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) playing.countDown()
                    }
                },
            )
            player.setMediaItem(MediaItem.fromUri(connection.server.mediaUrl(track.mediaUrl).toString()))
            player.prepare()
            player.play()
        }
        try {
            assertTrue("${track.codec} never played", playing.await(10, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }

    private inner class AssetSource(
        override val name: String,
    ) : UploadSource {
        private val bytes =
            instrumentation.context.assets
                .open(name)
                .use { it.readBytes() }
        override val size = bytes.size.toLong()

        override fun open(offset: Long) = bytes.inputStream(offset.toInt(), bytes.size - offset.toInt())
    }
}

private object NoTunnel : Tunnels {
    override fun newDeviceKey(): String = error("Unexpected tunnel")

    override fun checkAddress(address: String): Unit = error("Unexpected tunnel")

    override fun open(
        address: String,
        deviceKey: String,
    ): Tunnel = error("Unexpected tunnel")
}
