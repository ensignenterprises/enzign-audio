package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import okhttp3.Request
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlaybackEngineTest {
    private val wav = File(System.getProperty("enzign.fixture.wav")).readBytes()

    @Test
    fun authenticatedSeekBeforeSizeReadsTheRequestedBytes() {
        SyntheticHttpsServer().use { server ->
            val connection = DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}
            server.enqueue(MockResponse().setBody(Buffer().write(wav)))
            val offset = 8192
            server.enqueue(
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $offset-${wav.lastIndex}/${wav.size}")
                    .setBody(Buffer().write(wav, offset, wav.size - offset)),
            )
            MediaStream(connection, "/fixture.wav").use { stream ->
                assertEquals(offset.toLong(), stream.seek(offset.toLong()))
                val data = ByteArray(8)
                assertEquals(8, stream.read(data, 8))
                assertArrayEquals(wav.copyOfRange(offset, offset + 8), data)
                assertEquals("Bearer ${server.credential}", server.request().getHeader("Authorization"))
                val seek = server.request()
                assertEquals("bytes=$offset-", seek.getHeader("Range"))
                assertEquals("Bearer ${server.credential}", seek.getHeader("Authorization"))
            }
        }
    }

    private fun wholeFile() = MockResponse().setHeader("ETag", "\"synthetic\"").setBody(Buffer().write(wav))

    private fun rest(offset: Int) =
        MockResponse().setResponseCode(206).setHeader("ETag", "\"synthetic\"")
            .setHeader("Content-Range", "bytes $offset-${wav.lastIndex}/${wav.size}")
            .setBody(Buffer().write(wav, offset, wav.size - offset))

    /** A connection that drops during its first exchange may not deliver any answer, so this has one before the test. */
    private fun DeviceConnection.settle() =
        client.newCall(Request.Builder().url(server.mediaUrl("/first")).build()).execute().close()

    /** Reads up to the end of the file, or to the first failure. */
    private fun MediaStream.readAll(): ByteArray {
        val received = Buffer()
        val chunk = ByteArray(4096)
        while (true) {
            val read = transfer { read(chunk, chunk.size).toLong() }.toInt()
            if (read <= 0) return received.readByteArray()
            received.write(chunk, 0, read)
        }
    }

    @Test
    fun aDroppedStreamGoesOnFromTheSameByte() {
        SyntheticHttpsServer().use { server ->
            val connection = DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}
            var resumed = 0
            server.dispatch(object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/first") return MockResponse()
                    val offset = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                        ?: return wholeFile().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    assertEquals("\"synthetic\"", request.getHeader("If-Range"))
                    // The server drops a second connection too, once it has sent more.
                    return rest(offset).apply { if (resumed++ == 0) socketPolicy = SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY }
                }
            })
            connection.settle()
            MediaStream(connection, "/fixture.wav").use { stream ->
                val received = stream.readAll()
                stream.checkFailure()
                assertArrayEquals(wav, received)
            }
            assertEquals(2, resumed)
        }
    }

    @Test
    fun anotherVersionOfTheFileNeverContinuesTheOldOne() {
        SyntheticHttpsServer().use { server ->
            val connection = DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}
            server.enqueue(MockResponse())
            connection.settle()
            server.enqueue(wholeFile().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(MockResponse().setHeader("ETag", "\"retagged\"").setBody(Buffer().write(ByteArray(wav.size))))
            MediaStream(connection, "/fixture.wav").use { stream ->
                val received = stream.readAll()
                assertArrayEquals(wav.copyOf(received.size), received)
                // The engine opens an interrupted track again, where it was.
                assertThrows(StreamInterrupted::class.java) { stream.checkFailure() }
            }
        }
    }

    @Test
    fun aStreamThatCannotGoOnIsReportedAsInterrupted() {
        SyntheticHttpsServer().use { server ->
            val connection = DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}
            server.enqueue(MockResponse())
            connection.settle()
            server.enqueue(wholeFile().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(MockResponse().setResponseCode(503))
            MediaStream(connection, "/fixture.wav").use { stream ->
                assertTrue(stream.readAll().size < wav.size)
                assertThrows(StreamInterrupted::class.java) { stream.checkFailure() }
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test(timeout = 15000)
    fun bundledPlayerDecodesPausesSeeksAndReachesEnd() {
        SyntheticHttpsServer().use { server ->
            val connection = DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}
            server.dispatch(object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val range = request.getHeader("Range")
                    if (range == null) return MockResponse().setBody(Buffer().write(wav))
                    val offset = range.removePrefix("bytes=").removeSuffix("-").toInt()
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $offset-${wav.lastIndex}/${wav.size}")
                        .setBody(Buffer().write(wav, offset, wav.size - offset))
                }
            })
            MpvTrack(MediaStream(connection, "/fixture.wav"), silent = true).use { engine ->
                while (!engine.poll().ready) Thread.sleep(20)
                engine.pause(true)
                engine.seek(1250)
                while (engine.poll().seeks == 0L) Thread.sleep(20)
                Thread.sleep(150)
                val paused = engine.poll().position
                assertTrue("Paused at $paused", paused in 1000..1500)
                engine.pause(false)
                while (!engine.poll().ended) Thread.sleep(20)
                assertEquals("Bearer ${server.credential}", server.request().getHeader("Authorization"))
            }
        }
    }
}
