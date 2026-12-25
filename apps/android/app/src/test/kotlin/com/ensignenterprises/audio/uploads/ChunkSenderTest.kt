package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.models.Upload
import com.ensignenterprises.audio.api.models.UploadPolicy
import com.ensignenterprises.audio.api.models.UploadRequest
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime

private val problemJson = "application/problem+json".toMediaType()

private fun problem(code: Int) = HttpException(Response.error<Unit>(code, "".toResponseBody(problemJson)))

/** A server that stores chunks and can drop a response after storing it. */
private class FakeServer : UploadsApi {
    var stored = ByteArray(0)
    var size = 0L
    var completed = false
    var canceled = false
    var dropAfterStore = 0
    var failBeforeStore = 0
    var refuseOnComplete = false
    var startOverOnComplete = false
    val offsets = mutableListOf<Long>()

    private fun upload() =
        Upload(
            "u1",
            "root",
            "Uploads/song.mp3",
            size,
            stored.size.toLong(),
            completed,
            OffsetDateTime.now(),
            completed.takeIf { it },
        )

    override suspend fun createUpload(uploadRequest: UploadRequest): Upload {
        size = uploadRequest.propertySize
        return upload()
    }

    override suspend fun appendUpload(
        uploadOffset: Long,
        uploadId: String,
        body: RequestBody,
    ): Upload {
        offsets += uploadOffset
        if (failBeforeStore > 0) {
            failBeforeStore--
            throw IOException("connection reset")
        }
        if (uploadOffset !=
            stored.size.toLong()
        ) {
            throw problem(409)
        }
        stored += Buffer().also { body.writeTo(it) }.readByteArray()
        if (dropAfterStore > 0) {
            dropAfterStore--
            throw IOException("response lost")
        }
        return upload()
    }

    override suspend fun getUpload(uploadId: String) = upload()

    override suspend fun completeUpload(uploadId: String): Upload {
        if (refuseOnComplete) throw problem(400)
        if (startOverOnComplete) {
            startOverOnComplete = false
            stored = ByteArray(0)
            throw problem(409)
        }
        completed = true
        return upload()
    }

    override suspend fun cancelUpload(uploadId: String) {
        canceled = true
    }

    override suspend fun getUploadPolicy(): UploadPolicy = error("unused")
}

private class Bytes(
    private val data: ByteArray,
) : UploadSource {
    override val name = "song.mp3"
    override val size = data.size.toLong()
    var opens = 0

    override fun open(offset: Long): InputStream {
        opens++
        return ByteArrayInputStream(data, offset.toInt(), data.size - offset.toInt())
    }
}

class ChunkSenderTest {
    private val data = ByteArray(10_000) { (it % 251).toByte() }

    private fun send(
        server: FakeServer,
        source: Bytes = Bytes(data),
    ): Upload =
        runBlocking {
            val sender = ChunkSender(server, pause = {})
            sender.send(source, UploadRequest("root", "song.mp3", source.size, UPLOAD_FOLDER), 4096) {}
        }

    @Test
    fun sendsEveryChunkInOrderAndCompletes() {
        val server = FakeServer()
        val done = send(server)
        assertTrue(done.completed)
        assertArrayEquals(data, server.stored)
        assertEquals(listOf(0L, 4096L, 8192L), server.offsets)
    }

    @Test
    fun resumesFromTheServersOffsetAfterALostResponse() {
        val server = FakeServer().apply { dropAfterStore = 1 }
        val source = Bytes(data)
        send(server, source)
        assertArrayEquals(data, server.stored)
        // The server has the chunk, so reading goes on where it was.
        assertEquals(1, source.opens)
    }

    /** A library file stood in for the bytes until it changed. */
    @Test
    fun sendsAgainWhatTheServerLetGoOf() {
        val server = FakeServer().apply { startOverOnComplete = true }
        val done = send(server)
        assertTrue(done.completed)
        assertArrayEquals(data, server.stored)
        assertFalse(server.canceled)
    }

    @Test
    fun retriesAChunkTheServerNeverGot() {
        val server = FakeServer().apply { failBeforeStore = 2 }
        send(server)
        assertArrayEquals(data, server.stored)
    }

    @Test
    fun givesUpAfterRepeatedFailuresAndFreesTheUpload() {
        val server = FakeServer().apply { failBeforeStore = 100 }
        try {
            send(server)
        } catch (_: IOException) {
        }
        assertTrue(server.canceled)
    }

    @Test
    fun aRefusedFileIsCanceled() {
        val server = FakeServer().apply { refuseOnComplete = true }
        try {
            send(server)
        } catch (_: HttpException) {
        }
        assertTrue(server.canceled)
        assertFalse(server.completed)
    }
}
