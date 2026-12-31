package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.Tunnel
import com.ensignenterprises.audio.connection.Tunnels
import com.ensignenterprises.audio.downloads.DownloadFolder
import com.ensignenterprises.audio.downloads.DownloadPlace
import com.ensignenterprises.audio.downloads.SavedLibrary
import com.ensignenterprises.audio.downloads.SavedState
import com.ensignenterprises.audio.downloads.SavedTrack
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(UnstableApi::class)
class PlaybackEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val files = TemporaryFolder(instrumentation.targetContext.cacheDir)

    @Test
    fun playsPausesAndSeeksAuthenticatedSyntheticAudio() = withFixture(false, exercise = ::exercisePlayer)

    @Test
    fun editingQueueDuringNetworkBackoffStillRetries() = withFixture(true, exercise = ::exerciseRetry)

    @Test
    fun aFailedCleanVoiceResumesTheDownloadWithoutChangingTheSavedQueue() {
        val path = "/api/v1/media/tracks/part"
        val folder = DownloadFolder(files.root)
        val file = folder.audio("part")
        file.parentFile?.mkdirs()
        val assets = instrumentation.context.assets
        assets.open("tagged.wav").use { input -> file.outputStream().use { input.copyTo(it) } }
        val track = SavedTrack("part", "Part", path, SavedState.DONE, file.length(), "audio/wav")
        folder.save(SavedLibrary(tracks = mapOf(track.id to track)))
        val clean = "$path?voice=clean"
        withFixture(true, downloads = DownloadPlace(files.root), expectedPath = clean) { connection ->
            val playing = CountDownLatch(1)
            val scope = MainScope()
            lateinit var player: ExoPlayer
            instrumentation.runOnMainSync {
                player = playbackEngine(instrumentation.targetContext, connection)
                player.setAudioAttributes(AudioAttributes.DEFAULT, false)
                player.addListener(Media3Recovery(player, scope, downloaded = connection::downloaded))
                player.addListener(
                    object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying) playing.countDown()
                        }
                    },
                )
                val part = LibraryTrack(track.id, path, track.title, 5000, "wav", false, emptyList())
                val item = part.bookEntry(connection.server, "book", "Book", null).media3Item()
                player.setMediaItem(item.withMediaUrl(connection.server.mediaUrl(clean)), 1_000)
                player.prepare()
                player.play()
            }
            try {
                assertTrue("The download never played", playing.await(10, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    val item = checkNotNull(player.currentMediaItem)
                    assertEquals(connection.server.mediaUrl(path).toString(), item.localConfiguration?.uri.toString())
                    assertEquals(clean, item.localTrack()?.track?.mediaUrl)
                    assertEquals("book", item.bookId)
                    assertTrue(player.currentPosition >= 1_000)
                }
            } finally {
                instrumentation.runOnMainSync {
                    scope.cancel()
                    player.release()
                }
            }
        }
    }

    @Test
    fun aDroppedStreamPlaysToItsEndWithoutAnError() =
        withFixture(false, dropFirst = true) { connection ->
            val ended = CountDownLatch(1)
            val errors = AtomicInteger()
            val interruptions = AtomicInteger()
            lateinit var player: ExoPlayer
            instrumentation.runOnMainSync {
                player = playbackEngine(instrumentation.targetContext, connection)
                player.setAudioAttributes(AudioAttributes.DEFAULT, false)
                player.addListener(
                    object : Player.Listener {
                        private var started = false

                        override fun onPlayerError(error: PlaybackException) {
                            errors.incrementAndGet()
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (started && playbackState == Player.STATE_BUFFERING) interruptions.incrementAndGet()
                            if (playbackState == Player.STATE_READY) started = true
                            if (playbackState == Player.STATE_ENDED) ended.countDown()
                        }
                    },
                )
                val media = connection.server.mediaUrl("/api/v1/media/fixture-track?fixture=wav")
                player.setMediaItem(MediaItem.fromUri(media.toString()))
                player.prepare()
                player.play()
            }
            try {
                assertTrue("The track never ended", ended.await(30, TimeUnit.SECONDS))
                assertEquals(0, errors.get())
                assertEquals(0, interruptions.get())
            } finally {
                instrumentation.runOnMainSync { player.release() }
            }
        }

    private fun withFixture(
        failFirst: Boolean,
        dropFirst: Boolean = false,
        downloads: DownloadPlace? = null,
        expectedPath: String = "/api/v1/media/fixture-track?fixture=wav",
        exercise: (DeviceConnection) -> Unit,
    ) {
        val wav =
            instrumentation.context.assets
                .open("tagged.wav")
                .use { it.readBytes() }
        MockWebServer().use { server ->
            val leaf = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
            val keys = HandshakeCertificates.Builder().heldCertificate(leaf).build()
            server.useHttps(keys.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            if (failFirst) server.enqueue(MockResponse().setResponseCode(503))
            val whole =
                MockResponse()
                    .setHeader("Content-Type", "audio/wav")
                    .setHeader("Accept-Ranges", "bytes")
                    .setBody(Buffer().write(wav))
            if (dropFirst) {
                val tag = "\"synthetic\""
                val dropped = whole.clone().setHeader("ETag", tag)
                dropped.socketPolicy = SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY
                server.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            val from =
                                request
                                    .getHeader("Range")
                                    ?.removePrefix("bytes=")
                                    ?.removeSuffix("-")
                                    ?.toInt()
                            assertEquals(tag.takeIf { from != null }, request.getHeader("If-Range"))
                            if (from == null) return dropped
                            return MockResponse()
                                .setResponseCode(206)
                                .setHeader("ETag", tag)
                                .setHeader("Content-Type", "audio/wav")
                                .setHeader("Accept-Ranges", "bytes")
                                .setHeader("Content-Range", "bytes $from-${wav.lastIndex}/${wav.size}")
                                .setBody(Buffer().write(wav, from, wav.size - from))
                        }
                    }
            } else {
                server.enqueue(whole)
            }
            val pin = MessageDigest.getInstance("SHA-256").digest(leaf.certificate.publicKey.encoded).base64()
            val credential = ByteArray(32) { 7 }.base64()
            val record = LANConnection(address = "https://127.0.0.1:${server.port}", pin = pin, credential = credential)
            val connection =
                DeviceConnection(PairingRecord(lan = record), HomeOnly, downloads) { error("Unexpected revocation") }
            exercise(connection)
            val request = requireNotNull(server.takeRequest(10, TimeUnit.SECONDS))
            assertEquals(expectedPath, request.path)
            assertEquals("Bearer $credential", request.getHeader("Authorization"))
        }
    }

    private fun exerciseRetry(connection: DeviceConnection) {
        val playing = CountDownLatch(1)
        val scope = MainScope()
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = playbackEngine(instrumentation.targetContext, connection)
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            val media = connection.server.mediaUrl("/api/v1/media/fixture-track?fixture=wav")
            val item = MediaItem.fromUri(media.toString())
            player.addListener(Media3Recovery(player, scope))
            player.addListener(
                object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        player.addMediaItem(item)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) playing.countDown()
                    }
                },
            )
            player.setMediaItem(item)
            player.play()
            player.prepare()
        }
        try {
            assertTrue("Queue edit cancelled retry", playing.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(2, player.mediaItemCount)
                assertEquals(0, player.currentMediaItemIndex)
            }
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                player.release()
            }
        }
    }

    private fun exercisePlayer(connection: DeviceConnection) {
        val ready = CountDownLatch(1)
        val playing = CountDownLatch(1)
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = playbackEngine(instrumentation.targetContext, connection)
            // The fixture test runs without a foreground activity or media service.
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            player.addListener(
                object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) ready.countDown()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) playing.countDown()
                    }
                },
            )
            val media = connection.server.mediaUrl("/api/v1/media/fixture-track?fixture=wav")
            player.setMediaItem(MediaItem.fromUri(media.toString()))
            player.prepare()
        }
        try {
            assertTrue("Media3 never became ready", ready.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertTrue(player.isCurrentMediaItemSeekable)
                player.seekTo(1_000)
                assertEquals(1_000L, player.currentPosition)
                player.play()
            }
            assertTrue("Media3 never started playing", playing.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                player.pause()
                assertFalse(player.playWhenReady)
                player.play()
                player.stop()
                assertTrue(Util.shouldShowPlayButton(player))
            }
        } finally {
            instrumentation.runOnMainSync { player.release() }
        }
    }

    private fun ByteArray.base64(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
}

/** A home-only pairing never opens a tunnel. */
internal object HomeOnly : Tunnels {
    override fun newDeviceKey(): String = error("Unexpected tunnel")

    override fun checkAddress(address: String): Unit = error("Unexpected tunnel")

    override fun open(
        address: String,
        deviceKey: String,
    ): Tunnel = error("Unexpected tunnel")
}
