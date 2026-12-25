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
        var step = Attempt(api.createUpload(request), 0)
        val chunk = chunkBytes.coerceIn(1, MAX_CHUNK)
        val reader = SourceReader(source)
        try {
            while (!step.upload.completed) {
                val upload = step.upload
                progress(upload.offset)
                val left = upload.propertySize - upload.offset
                step =
                    if (left == 0L) {
                        attempt(step) { api.completeUpload(upload.id) }
                    } else {
                        val length = minOf(chunk.toLong(), left).toInt()
                        val body = withContext(io) { reader.read(upload.offset, length).toRequestBody(chunkType) }
                        attempt(step) { api.appendUpload(upload.offset, upload.id, body) }
                    }
            }
            return step.upload
        } finally {
            withContext(NonCancellable + io) {
                reader.close()
                // Refused, failed or abandoned: free the server's slot rather than wait for expiry.
                if (!step.upload.completed) runCatching { api.cancelUpload(step.upload.id) }
            }
        }
    }

    private class Attempt(
        val upload: Upload,
        val failures: Int,
    )

    /**
     * Sends a chunk, or completes the upload, which returns the same result when
     * repeated. After a failure, the upload is the server's view of it: a 409
     * means the server holds a different offset, for example after a lost
     * response, or let go of bytes.
     */
    private suspend fun attempt(
        last: Attempt,
        request: suspend () -> Upload,
    ): Attempt =
        try {
            Attempt(request(), 0)
        } catch (error: IOException) {
            Attempt(recover(last.upload, last.failures + 1, error), last.failures + 1)
        } catch (error: HttpException) {
            if (error.code() != CONFLICT) throw error
            Attempt(recover(last.upload, last.failures + 1, error), last.failures + 1)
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
}

/** Reads a file in order, and opens it again to go back. */
private class SourceReader(
    private val source: UploadSource,
) {
    private var input: InputStream? = null
    private var position = 0L

    fun read(
        offset: Long,
        length: Int,
    ): ByteArray {
        if (offset != position) close()
        val stream = input ?: source.open(offset).also { input = it }
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = stream.read(buffer, read, length - read)
            if (n < 0) throw IOException("The file is shorter than it said")
            read += n
        }
        position = offset + length
        return buffer
    }

    fun close() {
        runCatching { input?.close() }
        input = null
    }
}
