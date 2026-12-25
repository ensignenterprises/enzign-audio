package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.models.Upload
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.folders.folderRequest
import com.ensignenterprises.audio.folders.problemDetail

/** Where a file is in its upload. */
internal sealed interface UploadState {
    data object Waiting : UploadState

    data class Sending(
        val sent: Long,
    ) : UploadState

    /**
     * In the library folder. [indexed] reports whether the library lists it or
     * is about to, and [existing] whether it was there before.
     */
    data class Done(
        val indexed: Boolean,
        val existing: Boolean = false,
    ) : UploadState

    /** The folder doesn't take this type of file, or the file is empty or too large. */
    data object Refused : UploadState

    /** [detail] is the server's explanation, when it gave one. */
    data class Failed(
        val detail: String?,
    ) : UploadState
}

internal class UploadItem(
    val source: UploadSource,
    val request: UploadRequest,
) {
    var state by mutableStateOf<UploadState>(UploadState.Waiting)

    val finished get() = state !is UploadState.Waiting && state !is UploadState.Sending

    /** Sends the file and returns the finished upload, or null when [state] says why not. */
    suspend fun send(
        sender: ChunkSender,
        chunkBytes: Int,
    ): Upload? {
        state = UploadState.Sending(0)
        val result =
            try {
                folderRequest { sender.send(source, request, chunkBytes) { state = UploadState.Sending(it) } }
            } catch (e: SecurityException) {
                // The picker's read permission was revoked.
                Result.failure(e)
            } catch (e: IllegalArgumentException) {
                Result.failure(e)
            }
        state =
            result.fold(
                onSuccess = { UploadState.Done(it.indexed == true, it.existing == true) },
                onFailure = { UploadState.Failed(problemDetail(it)) },
            )
        return result.getOrNull()
    }
}

/** How far the queue is. */
internal data class UploadCounts(
    val total: Int = 0,
    val added: Int = 0,
    val existing: Int = 0,
    val failed: Int = 0,
) {
    val finished get() = added + existing + failed
    val busy get() = finished < total
}

internal fun countUploads(items: List<UploadItem>): UploadCounts {
    var added = 0
    var existing = 0
    var failed = 0
    for (item in items) {
        when (val state = item.state) {
            is UploadState.Done -> if (state.existing) existing++ else added++
            is UploadState.Failed, UploadState.Refused -> failed++
            is UploadState.Sending, UploadState.Waiting -> Unit
        }
    }
    return UploadCounts(items.size, added, existing, failed)
}
