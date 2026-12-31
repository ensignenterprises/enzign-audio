package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairingRecord
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Tracks this device can't play as they are play from the server's conversion. */
@OptIn(UnstableApi::class)
class UnplayableTrackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val garbage = ByteArray(GARBAGE_BYTES) { 0x55 }

    @Test
    fun aTrackMedia3CannotReadPlaysConverted() {
        val result = play(garbage, asset("tagged.m4a"))
        assertTrue("The conversion never played to its end", result.ended)
        assertEquals(listOf(ORIGINAL, CONVERTED), result.requests.distinct())
        assertEquals("The saved queue asks for another file", CONVERTED, result.savedUrl)
    }

    /** Media3 reports no error for these, and would play them in silence. */
    @Test
    fun aTrackWithoutADecoderPlaysConverted() {
        val result = play(asset("undecodable.m4a"), asset("tagged.m4a"))
        assertTrue("The conversion never played to its end", result.ended)
        assertTrue("Never asked for a conversion: ${result.requests}", CONVERTED in result.requests)
    }

    @Test
    fun aConversionThatFailsTooPausesInsteadOfLooping() {
        val result = play(garbage, garbage)
        assertFalse(result.ended)
        assertFalse(result.playWhenReady)
        assertEquals(listOf(ORIGINAL, CONVERTED), result.requests)
    }

    @Test
    fun aConversionWithoutADecoderPausesInsteadOfPlayingSilence() {
        val result = play(asset("undecodable.m4a"), asset("undecodable.m4a"))
        assertFalse(result.ended)
        assertFalse(result.playWhenReady)
    }

    /** The server drops a conversion that waits unread, as one that was opened early would. */
    @Test
    fun aConvertedNextTrackIsNotOpenedEarly() {
        assertEquals(listOf(ORIGINAL), openedWhilePlaying(CONVERTED_NEXT))
        assertEquals(listOf(ORIGINAL, NEXT), openedWhilePlaying(NEXT))
        // With a short track first, Media3 loads the second already and would open the third.
        assertEquals(listOf(SHORT, ORIGINAL), openedWhilePlaying(ORIGINAL, CONVERTED_NEXT, first = SHORT))
    }

    /** Which tracks the player opens while the current one is still far from its end. */
    private fun openedWhilePlaying(
        vararg next: String,
        first: String = ORIGINAL,
    ): List<String> =
        MockWebServer().use { server ->
            val long = silence(LONG_SECONDS)
            val connection = server.serve { path -> if (path == ORIGINAL) long else asset("tagged.m4a") }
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
                player.setMediaItems(
                    listOf(first, *next).map { MediaItem.fromUri(connection.server.mediaUrl(it).toString()) },
                )
                player.prepare()
                player.play()
            }
            try {
                assertTrue("Never played", playing.await(WAIT_SECONDS, TimeUnit.SECONDS))
                // Long enough to fill the buffer of the current track and turn to the next.
                Thread.sleep(SETTLE_MS)
            } finally {
                instrumentation.runOnMainSync { player.release() }
            }
            server.paths().distinct()
        }

    /** A WAV file of 8-bit audio at 8 kHz, longer than the player buffers. */
    private fun silence(seconds: Int): ByteArray {
        val size = seconds * WAV_RATE
        return Buffer()
            .writeUtf8("RIFF")
            .writeIntLe(size + 36)
            .writeUtf8("WAVEfmt ")
            .writeIntLe(16)
            .writeShortLe(1)
            .writeShortLe(1)
            .writeIntLe(WAV_RATE)
            .writeIntLe(WAV_RATE)
            .writeShortLe(1)
            .writeShortLe(8)
            .writeUtf8("data")
            .writeIntLe(size)
            .write(ByteArray(size) { -128 })
            .readByteArray()
    }

    private fun MockWebServer.paths() = List(requestCount) { checkNotNull(takeRequest().path) }

    private class Result(
        val ended: Boolean,
        val playWhenReady: Boolean,
        val savedUrl: String?,
        val requests: List<String>,
    )

    private fun asset(name: String) =
        instrumentation.context.assets
            .open(name)
            .use { it.readBytes() }

    /** Plays one track until it ends or the player gives up. */
    private fun play(
        original: ByteArray,
        converted: ByteArray,
    ): Result =
        MockWebServer().use { server ->
            val connection = server.serve { path -> if (path == CONVERTED) converted else original }
            val done = CountDownLatch(1)
            val scope = MainScope()
            lateinit var player: ExoPlayer
            lateinit var result: Result
            instrumentation.runOnMainSync {
                player = playbackEngine(instrumentation.targetContext, connection)
                player.setAudioAttributes(AudioAttributes.DEFAULT, false)
                player.addListener(Media3Recovery(player, scope))
                player.addListener(
                    object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) done.countDown()
                        }

                        override fun onPlayWhenReadyChanged(
                            playWhenReady: Boolean,
                            reason: Int,
                        ) {
                            if (!playWhenReady) done.countDown()
                        }
                    },
                )
                val track = LibraryTrack("odd", ORIGINAL, "Odd", TRACK_MS, "aac", false, emptyList())
                val item = track.bookEntry(connection.server, "book", "Book", null).media3Item()
                player.setMediaItem(item.withMediaUrl(connection.server.mediaUrl(ORIGINAL)))
                player.prepare()
                player.play()
            }
            try {
                done.await(WAIT_SECONDS, TimeUnit.SECONDS)
            } finally {
                instrumentation.runOnMainSync {
                    result =
                        Result(
                            player.playbackState == Player.STATE_ENDED,
                            player.playWhenReady,
                            player.currentMediaItem
                                ?.localTrack()
                                ?.track
                                ?.mediaUrl,
                            server.paths(),
                        )
                    scope.cancel()
                    player.release()
                }
            }
            result
        }

    private fun MockWebServer.serve(body: (String) -> ByteArray): DeviceConnection {
        val leaf = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val keys = HandshakeCertificates.Builder().heldCertificate(leaf).build()
        useHttps(keys.sslSocketFactory(), false)
        dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val bytes = body(checkNotNull(request.path))
                    val from =
                        request
                            .getHeader("Range")
                            ?.removePrefix("bytes=")
                            ?.substringBefore('-')
                            ?.toInt()
                    val answer = MockResponse().setHeader("ETag", "\"synthetic\"").setHeader("Accept-Ranges", "bytes")
                    if (from == null) return answer.setBody(Buffer().write(bytes))
                    return answer
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $from-${bytes.lastIndex}/${bytes.size}")
                        .setBody(Buffer().write(bytes, from, bytes.size - from))
                }
            }
        start(InetAddress.getByName("127.0.0.1"), 0)
        val pin = MessageDigest.getInstance("SHA-256").digest(leaf.certificate.publicKey.encoded).base64()
        val record = LANConnection("https://127.0.0.1:$port", pin, ByteArray(32) { 7 }.base64())
        return DeviceConnection(PairingRecord(lan = record), HomeOnly) { error("Unexpected revocation") }
    }

    private fun ByteArray.base64(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

    private companion object {
        const val ORIGINAL = "/api/v1/media/tracks/odd"
        const val CONVERTED = "$ORIGINAL?formats=mp4%3Aaac"
        const val SHORT = "/api/v1/media/tracks/short"
        const val NEXT = "/api/v1/media/tracks/next"
        const val CONVERTED_NEXT = "$NEXT?formats=mp4%3Aaac"
        const val LONG_SECONDS = 300
        const val WAV_RATE = 8000
        const val SETTLE_MS = 4000L
        const val GARBAGE_BYTES = 200_000
        const val TRACK_MS = 2000L
        const val WAIT_SECONDS = 20L
    }
}
