package com.ensignenterprises.audio.downloads

import com.ensignenterprises.audio.connection.OriginalOnly
import com.ensignenterprises.audio.connection.PairedOrigin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection.HTTP_BAD_GATEWAY
import java.net.HttpURLConnection.HTTP_GATEWAY_TIMEOUT
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_PARTIAL
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

internal sealed interface Fetched {
    data class Done(
        val track: SavedTrack,
    ) : Fetched

    /** The server doesn't have it now. */
    data object Missing : Fetched

    /** Nobody answered. */
    data object Offline : Fetched

    /** The server answered but can't send this file, such as one it fails to convert. */
    data object Failed : Fetched

    /** The answer broke off, because of the network or this file. [progressed] if the next try starts further on. */
    data class Broken(
        val progressed: Boolean,
    ) : Fetched

    data object NoSpace : Fetched
}

/** Downloads one audio file, going on from an unfinished one when it is still the same version. */
internal class TrackDownload(
    private val folder: DownloadFolder,
    private val source: DownloadSource,
) {
    /** How much room each track that didn't fit still needs, so it isn't fetched only to be thrown away again. */
    private val needs = ConcurrentHashMap<String, Long>()

    suspend fun fetch(
        track: SavedTrack,
        received: (Long) -> Unit,
    ): Fetched =
        withContext(Dispatchers.IO) {
            // A connection that is closing may still be writing the same file.
            folder.writing.withLock { if (hasRoom(needs[track.id] ?: 0)) ask(track, received) else Fetched.NoSpace }
        }

    private suspend fun ask(
        track: SavedTrack,
        received: (Long) -> Unit,
    ): Fetched {
        val part = UnfinishedFile(folder, track.id)
        val url = PairedOrigin.mediaUrl(track.path)
        val request = Request.Builder().url(url).tag(OriginalOnly::class.java, OriginalOnly)
        part.version?.let { request.header("Range", "bytes=${part.size}-").header("If-Range", it) }
        val call = source.calls.newCall(request.build())
        val fetched = cancellable(call) { answer(call)?.use { save(track, it, part, received) } }
        // The connection can also break before the answer because of this file alone.
        return fetched ?: if (source.isUp()) Fetched.Broken(progressed = false) else Fetched.Offline
    }

    private fun hasRoom(bytes: Long) = folder.usableSpace >= bytes + SPARE_BYTES

    /** Reading blocks, so stopping the coroutine has to break the connection. */
    private suspend fun cancellable(
        call: Call,
        work: suspend () -> Fetched?,
    ): Fetched? =
        coroutineScope {
            val stop =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
            work().also { stop.cancel() }
        }

    private fun answer(call: Call): Response? =
        try {
            call.execute()
        } catch (_: IOException) {
            null
        }

    private suspend fun save(
        track: SavedTrack,
        response: Response,
        part: UnfinishedFile,
        received: (Long) -> Unit,
    ): Fetched =
        when (response.code) {
            HTTP_OK -> receive(track, response, part, 0, received)
            HTTP_PARTIAL ->
                if (response.header("Content-Range").orEmpty().startsWith("bytes ${part.size}-")) {
                    receive(track, response, part, part.size, received)
                } else {
                    startOver(part)
                }
            UNSATISFIABLE -> startOver(part)
            HTTP_NOT_FOUND, HTTP_GONE -> Fetched.Missing
            // The tunnel reports a server that it can't reach this way.
            HTTP_BAD_GATEWAY, HTTP_GATEWAY_TIMEOUT -> Fetched.Offline
            else -> Fetched.Failed
        }

    /** The unfinished file isn't a start of what the server has. */
    private fun startOver(part: UnfinishedFile): Fetched {
        part.delete()
        return Fetched.Broken(progressed = false)
    }

    private suspend fun receive(
        track: SavedTrack,
        response: Response,
        part: UnfinishedFile,
        offset: Long,
        received: (Long) -> Unit,
    ): Fetched {
        val body = checkNotNull(response.body)
        val length = body.contentLength()
        val tag = response.header("ETag").orEmpty()
        // The old start of a file that has to begin again only takes up room.
        if (offset == 0L) part.delete()
        val outcome =
            try {
                if (!hasRoom(length.coerceAtLeast(0))) {
                    Fetched.NoSpace
                } else {
                    part.begin(offset, tag)
                    val roomy = part.append(body.source(), received) { hasRoom(0) }
                    if (roomy) finish(track, response, part, offset + length, length >= 0) else Fetched.NoSpace
                }
            } catch (_: IOException) {
                coroutineContext.ensureActive()
                val progressed = part.size > offset && tag.isNotEmpty()
                if (hasRoom(0)) Fetched.Broken(progressed) else Fetched.NoSpace
            }
        if (outcome == Fetched.NoSpace) needs[track.id] = stillNeeded(part.size - offset, length, tag)
        // Without a version it can't be continued.
        if (outcome !is Fetched.Done && tag.isEmpty()) part.delete()
        return outcome
    }

    private fun stillNeeded(
        arrived: Long,
        length: Long,
        tag: String,
    ): Long =
        when {
            // It says nothing about its length, but it is longer than this.
            length < 0 -> arrived + UnfinishedFile.CHECK_EVERY
            // Without a version it starts over.
            tag.isEmpty() -> length
            else -> length - arrived
        }

    /** A converted song has no length; the server breaks the connection if it can't finish one. */
    private fun finish(
        track: SavedTrack,
        response: Response,
        part: UnfinishedFile,
        expected: Long,
        known: Boolean,
    ): Fetched {
        val size = part.size
        if (size == 0L || (known && size != expected)) return Fetched.Broken(progressed = false)
        part.finish()
        val type = response.header("Content-Type").orEmpty()
        val tag = response.header("ETag").orEmpty()
        return Fetched.Done(track.copy(state = SavedState.DONE, bytes = size, type = type, tag = tag))
    }

    private companion object {
        const val UNSATISFIABLE = 416

        // Leaves room for the system and for this app's other files.
        const val SPARE_BYTES = 200L * 1024 * 1024
    }
}
