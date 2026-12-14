package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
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
            PlaybackEngine(MediaStream(connection, "/fixture.wav"), silent = true).use { engine ->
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
