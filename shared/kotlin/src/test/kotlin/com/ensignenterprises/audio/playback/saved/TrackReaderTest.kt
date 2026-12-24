package com.ensignenterprises.audio.playback.saved

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.random.Random

class TrackReaderTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val folder get() = File(temporary.root, "audio")
    private var clock = System.currentTimeMillis()
    private var savesData = false
    private val url = "https://paired-server.invalid/api/v1/media/tracks/synthetic".toHttpUrl()
    private val track = Random(1).nextBytes(PIECE * 3 + 1000)
    private val server = FakeServer(track)

    private fun audio(
        limit: Long = Long.MAX_VALUE,
        spare: Long = 0,
    ) = SavedAudio(folder, limit, spare, { clock }) { savesData }

    private fun reader(audio: SavedAudio = audio()) = TrackReader(server, audio.track(url))

    private fun TrackReader.readTo(
        end: Int,
        from: Int = 0,
    ): ByteArray {
        val buffer = ByteArray(10_000)
        var received = ByteArray(0)
        open(from.toLong())
        while (from + received.size < end) {
            val read = read(buffer, 0, minOf(buffer.size, end - from - received.size))
            if (read < 0) break
            received += buffer.copyOf(read)
        }
        return received
    }

    @Test
    fun aTrackPlaysAgainWithoutDownloadingIt() {
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        assertEquals(listOf("0-"), server.requests)
        // Also after the app restarts. The server was asked a moment ago.
        reader().use {
            assertArrayEquals(track, it.readTo(track.size))
            assertEquals(-1, it.read(ByteArray(1), 0, 1))
        }
        assertEquals(listOf("0-"), server.requests)
        clock += HOUR
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        assertEquals(listOf("0-", "check"), server.requests)
    }

    @Test
    fun downloadsOnlyWhatIsMissing() {
        // A listener starts in the second piece, so only the third and the last are whole.
        val from = PIECE + 5
        assertArrayEquals(track.copyOfRange(from, track.size), reader().use { it.readTo(track.size, from) })
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        assertEquals(listOf("$from-", "0-${PIECE * 2}"), server.requests)
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        assertEquals(2, server.requests.size)
    }

    @Test
    fun skippingAroundReadsTheRightBytes() {
        reader().use { reader ->
            val random = Random(2)
            repeat(40) {
                val from = random.nextInt(track.size)
                val end = minOf(track.size, from + random.nextInt(PIECE))
                assertArrayEquals(track.copyOfRange(from, end), reader.readTo(end, from))
            }
        }
    }

    @Test
    fun survivesTheSystemDeletingFiles() {
        reader().use { it.readTo(track.size) }
        val files = folder.walk().filter(File::isFile).toList()
        files.filter { it.name.startsWith("1-") }.forEach(File::delete)
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        assertEquals("$PIECE-${PIECE * 2}", server.requests.last())
        reader().use { reader ->
            reader.readTo(PIECE + 10)
            folder.deleteRecursively()
            val rest = ByteArray(1000)
            assertEquals(1000, reader.read(rest, 0, 1000))
            assertArrayEquals(track.copyOfRange(PIECE + 10, PIECE + 1010), rest)
        }
    }

    @Test
    fun aDroppedAnswerGoesOnFromTheSameByte() {
        server.dropAfter = 300_000
        reader().use { reader -> assertArrayEquals(track, reader.readTo(track.size)) }
        assertEquals("0-", server.requests[0])
        assertEquals("300000-", server.requests[1])
        // The piece that was cut in two is whole.
        reader().use { reader -> assertArrayEquals(track, reader.readTo(track.size)) }
        assertEquals(2, server.requests.size)
        // The next request can meet the same trouble before it gets an answer.
        server.dropAfter = 300_000
        server.refused = 1
        TrackReader(server, null).use { reader -> assertArrayEquals(track, reader.readTo(track.size)) }
        assertEquals(listOf("0-", "300000-", "300000-"), server.requests.drop(2))
        assertEquals(3, server.drops)
        // A dropped answer that can't be continued is for the player to handle.
        server.offline = true
        val other = TrackReader(server, null)
        assertThrows(IOException::class.java) { other.readTo(track.size) }
    }

    @Test
    fun aPlayerThatMovedOnGetsItsThreadBackAtOnce() {
        server.dropAfter = 300_000
        server.trouble = IOException("wrapped by the player", InterruptedIOException())
        TrackReader(server, null).use { reader ->
            assertThrows(IOException::class.java) { reader.readTo(track.size) }
        }
        assertEquals(listOf("0-"), server.requests)
        // A timeout has the same type, but the song still needs its rest.
        server.dropAfter = 300_000
        server.trouble = SocketTimeoutException()
        TrackReader(server, null).use { reader -> assertArrayEquals(track, reader.readTo(track.size)) }
    }

    @Test
    fun neverMixesTwoVersions() {
        reader().use { it.readTo(PIECE + 10) }
        val retagged = Random(3).nextBytes(track.size)
        server.replace(retagged, "\"second\"")
        // Within minutes the first piece is still trusted, but nothing may follow it.
        reader().use { reader -> assertThrows(AnotherVersion::class.java) { reader.readTo(track.size) } }
        assertArrayEquals(retagged, reader().use { it.readTo(track.size) })
        assertArrayEquals(retagged, reader().use { it.readTo(track.size) })

        server.replace(track, "\"third\"")
        clock += HOUR
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
    }

    @Test
    fun aFullDeviceStillForgetsAnOldVersion() {
        reader().use { it.readTo(PIECE + 10) }
        val retagged = Random(4).nextBytes(track.size)
        server.replace(retagged, "\"second\"")
        val full = audio(spare = Long.MAX_VALUE)
        reader(full).use { reader -> assertThrows(AnotherVersion::class.java) { reader.readTo(track.size) } }
        assertArrayEquals(retagged, reader(full).use { it.readTo(track.size) })
    }

    @Test
    fun skippingDuringTheCheckGivesUp() {
        reader().use { it.readTo(PIECE) }
        clock += HOUR
        server.interrupted = true
        val asked = server.requests.size
        reader().use { reader -> assertThrows(InterruptedIOException::class.java) { reader.open(0) } }
        assertEquals(asked + 1, server.requests.size)
    }

    @Test
    fun playsSavedAudioWithoutAConnection() {
        reader().use { it.readTo(PIECE * 2) }
        clock += HOUR
        server.offline = true
        reader().use { reader ->
            assertArrayEquals(track.copyOf(PIECE * 2), reader.readTo(PIECE * 2))
            assertThrows(IOException::class.java) { reader.read(ByteArray(10), 0, 10) }
        }
    }

    @Test
    fun aLiveConversionPassesThrough() {
        server.live = true
        reader().use { reader ->
            assertNull(reader.open(0))
            val buffer = ByteArray(track.size + 1)
            var size = 0
            while (true) {
                val read = reader.read(buffer, size, minOf(10_000, buffer.size - size))
                if (read < 0) break
                size += read
            }
            assertArrayEquals(track, buffer.copyOf(size))
        }
        assertFalse(folder.exists())
    }

    @Test
    fun savesNothingWithoutAVersionTagOrRoom() {
        server.replace(track, "")
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
        server.replace(track, "\"first\"")
        assertArrayEquals(track, reader(audio(spare = Long.MAX_VALUE)).use { it.readTo(track.size) })
        assertArrayEquals(track, reader(audio(limit = track.size.toLong())).use { it.readTo(track.size) })
        val closed = audio().also(SavedAudio::close)
        assertArrayEquals(track, reader(closed).use { it.readTo(track.size) })
        assertTrue(folder.walk().none(File::isFile))
    }

    @Test
    fun removesTheTrackPlayedLongestAgo() {
        val audio = audio(limit = track.size * 2L + PIECE)
        val urls = List(3) { "$url-$it".toHttpUrl() }
        urls.forEach { next ->
            clock += HOUR
            TrackReader(server, audio.track(next)).use { it.readTo(track.size) }
        }
        val saved = urls.map { audio.track(it).version != null }
        assertEquals(listOf(false, true, true), saved)
    }

    @Test
    fun aLiveConversionDoesNotGoOnInACopyThatWasFinishedMeanwhile() {
        server.live = true
        reader().use { reader ->
            reader.readTo(PIECE)
            // The player goes back to the start with what it learned from the conversion.
            assertNull(reader.open(0))
            server.live = false
            assertThrows(AnotherVersion::class.java) { reader.open(0) }
        }
        assertArrayEquals(track, reader().use { it.readTo(track.size) })
    }

    @Test
    fun aSmallerCopyIsCheckedAgainAtHome() {
        server.replace(track, "\"high-synthetic\"")
        savesData = true
        repeat(2) { reader().use { it.readTo(track.size) } }
        assertEquals(listOf("0-"), server.requests)
        savesData = false
        val original = Random(2).nextBytes(PIECE * 5)
        server.replace(original, "\"original\"")
        assertArrayEquals(original, reader().use { it.readTo(original.size) })
        assertEquals(listOf("0-", "check", "0-"), server.requests)
    }

    private class FakeServer(
        private var body: ByteArray,
    ) : TrackRemote {
        val requests = mutableListOf<String>()
        var offline = false
        var live = false
        var interrupted = false
        var dropAfter: Int? = null
        var trouble = IOException("dropped")

        /** How many requests fail after an answer broke off. */
        var refused = 0
        var drops = 0
        private var tag = "\"first\""
        private var next = 0
        private var end = 0
        private var sent = 0

        fun replace(
            body: ByteArray,
            tag: String,
        ) {
            this.body = body
            this.tag = tag
        }

        override fun open(
            position: Long,
            end: Long?,
            tag: String?,
        ): TrackVersion? {
            requests += "$position-${end ?: ""}"
            if (offline || (tag != null && refused-- > 0)) throw IOException("offline")
            if (tag != null && tag != this.tag) throw AnotherVersion()
            next = position.toInt()
            this.end = end?.toInt() ?: body.size
            sent = 0
            return TrackVersion(this.tag, body.size.toLong(), "audio/flac").takeUnless { live }
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            count: Int,
        ): Int {
            if (offline) throw IOException("offline")
            val drop = dropAfter
            if (drop != null && sent >= drop) {
                dropAfter = null
                throw trouble
            }
            val size = minOf(count, end - next, (drop ?: Int.MAX_VALUE) - sent)
            if (size == 0) return -1
            body.copyInto(buffer, offset, next, next + size)
            next += size
            sent += size
            return size
        }

        override fun current(tag: String): Boolean {
            requests += "check"
            if (interrupted) throw InterruptedIOException()
            if (offline) throw IOException("offline")
            return tag == this.tag
        }

        override fun drop(error: IOException): Boolean {
            drops++
            return true
        }

        override fun close() = Unit
    }

    private companion object {
        const val PIECE = TrackPieces.PIECE
        const val HOUR = 60 * 60 * 1000L
    }
}
