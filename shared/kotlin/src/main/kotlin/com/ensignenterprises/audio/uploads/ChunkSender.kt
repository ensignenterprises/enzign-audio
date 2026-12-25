package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.models.Upload
import com.ensignenterprises.audio.api.models.UploadRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.IOException
import java.io.InputStream

/** A picked file the app can read from any byte offset. */
internal interface UploadSource {
    val name: String
    val size: Long

    /** The folders the file was in, from the chosen one down. Empty for a file chosen on its own. */
    val folders: List<String> get() = emptyList()

    /** Finds the file again after a restart, or null when it can't be. */
    val reference: String? get() = null

    /** Opens the file positioned at [offset]. Fails if the file is no longer [size] bytes. */
    fun open(offset: Long): InputStream
}

// Six retries wait about a minute in all, longer than the server takes to
// release an upload whose connection dropped mid-chunk.
private const val MAX_RETRIES = 6
private const val RETRY_BASE_MS = 1_000L
private const val CONFLICT = 409
private const val MAX_CHUNK = 4 shl 20
private val chunkType = "application/octet-stream".toMediaType()

/**
 * Sends one file in chunks and completes it. A dropped connection is retried
 * from the offset the server reports, so a switch between home and the
 * tunnel loses at most one chunk.
 */
internal class ChunkSender(
    private val api: UploadsApi,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun send(
        source: UploadSource,
        request: UploadRequest,
        chunkBytes: Int,
        progress: (Long) -> Unit,
    ): Upload {
        var upload = api.createUpload(request)
        val chunk = chunkBytes.coerceIn(1, MAX_CHUNK)
        var failures = 0
        var input: InputStream? = null
        var finished = false
        try {
            while (upload.offset < upload.propertySize) {
                progress(upload.offset)
                val offset = upload.offset
                val stream = input ?: withContext(io) { source.open(offset) }.also { input = it }
                val length = minOf(chunk.toLong(), upload.propertySize - offset).toInt()
                val body = withContext(io) { readChunk(stream, length).toRequestBody(chunkType) }
                val attempt = sendChunk(upload, body, failures)
                upload = attempt.upload
                failures = attempt.failures
                if (failures > 0) {
                    withContext(io) { input?.close() }
                    input = null
                }
            }
            progress(upload.offset)
            return complete(upload.id).also { finished = true }
        } finally {
            withContext(NonCancellable + io) {
                runCatching { input?.close() }
                // Refused, failed or abandoned: free the server's slot rather than wait for expiry.
                if (!finished) runCatching { api.cancelUpload(upload.id) }
            }
        }
    }

    private class Attempt(
        val upload: Upload,
        val failures: Int,
    )

    /** Sends a chunk. After a failure, the upload is the server's view of it. */
    private suspend fun sendChunk(
        upload: Upload,
        body: RequestBody,
        failures: Int,
    ): Attempt =
        try {
            Attempt(api.appendUpload(upload.offset, upload.id, body), 0)
        } catch (error: IOException) {
            Attempt(recover(upload, failures + 1, error), failures + 1)
        } catch (error: HttpException) {
            // A 409 means the server holds a different offset, for example
            // after a lost response: resume from the server's.
            if (error.code() != CONFLICT) throw error
            Attempt(recover(upload, failures + 1, error), failures + 1)
        }

    /** Completing again after a lost response returns the same result. */
    private suspend fun complete(id: String): Upload {
        var failures = 0
        while (true) {
            try {
                return api.completeUpload(id)
            } catch (error: IOException) {
                retryComplete(++failures, error)
            } catch (error: HttpException) {
                if (error.code() != CONFLICT) throw error
                retryComplete(++failures, error)
            }
        }
    }

    private suspend fun retryComplete(
        failures: Int,
        error: Exception,
    ) {
        if (failures > MAX_RETRIES) throw error
        pause(RETRY_BASE_MS shl (failures - 1))
    }

    /** Waits, then reads the server's offset. If that fails too, the next append finds out. */
    private suspend fun recover(
        upload: Upload,
        failures: Int,
        error: Exception,
    ): Upload {
        if (failures > MAX_RETRIES) throw error
        pause(RETRY_BASE_MS shl (failures - 1))
        return try {
            api.getUpload(upload.id)
        } catch (_: IOException) {
            upload
        }
    }

    private fun readChunk(
        input: InputStream,
        length: Int,
    ): ByteArray {
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) throw IOException("The file is shorter than it said")
            read += n
        }
        return buffer
    }
}
