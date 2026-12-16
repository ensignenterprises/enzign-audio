package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.api.models.UploadPolicy
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.folders.folderRequest
import com.ensignenterprises.audio.folders.problemDetail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Whether this device may upload, as last read from the server. */
internal sealed interface UploadAccess {
    data object Loading : UploadAccess

    data object Unavailable : UploadAccess

    data class Ready(
        val policy: UploadPolicy,
    ) : UploadAccess
}

/** Where a file is in its upload. */
internal sealed interface UploadState {
    data object Waiting : UploadState

    data class Sending(
        val sent: Long,
    ) : UploadState

    /** Stored in the library folder. [indexed] is false for books the library does not list yet. */
    data class Done(
        val indexed: Boolean,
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
}

/** Holds the upload policy and sends picked files one at a time. */
internal class Uploads(
    private val api: UploadsApi,
    private val scope: CoroutineScope,
    private val scratchDir: File,
) {
    var access by mutableStateOf<UploadAccess>(UploadAccess.Loading)
        private set
    val items = mutableStateListOf<UploadItem>()

    /** Increases after audio is added, so shelves know to reload. */
    var changes by mutableIntStateOf(0)
        private set
    private var sending = false

    val allowed get() = (access as? UploadAccess.Ready)?.policy?.allowed == true

    suspend fun refresh() {
        access = folderRequest { api.getUploadPolicy() }.fold({ UploadAccess.Ready(it) }, { UploadAccess.Unavailable })
    }

    fun retry() {
        scope.launch { refresh() }
    }

    /** Queues files for [folder]. Files of a type it doesn't take fail at once. */
    fun add(
        files: List<UploadSource>,
        folder: UploadFolder,
    ) {
        val policy = (access as? UploadAccess.Ready)?.policy ?: return
        val target = uploadFolder(folder.kind, files.map { it.name })
        for (file in files) {
            val name = safeName(file.name)
            val item = UploadItem(file, UploadRequest(folder.rootId, name ?: file.name, file.size, target))
            item.state =
                when {
                    name == null || extensionOf(name) !in folder.extensions -> UploadState.Refused
                    file.size <= 0 || file.size > policy.maxFileBytes -> UploadState.Refused
                    else -> UploadState.Waiting
                }
            items.add(item)
        }
        if (!sending) scope.launch { sendAll(policy.chunkBytes) }
    }

    fun clearFinished() {
        items.removeAll { it.state !is UploadState.Waiting && it.state !is UploadState.Sending }
    }

    private suspend fun sendAll(chunkBytes: Int) {
        sending = true
        try {
            while (true) {
                val next = items.firstOrNull { it.state == UploadState.Waiting } ?: break
                send(next, chunkBytes)
            }
        } finally {
            sending = false
        }
    }

    private suspend fun send(
        item: UploadItem,
        chunkBytes: Int,
    ) {
        item.state = UploadState.Sending(0)
        val result =
            try {
                folderRequest {
                    val scratch = withContext(Dispatchers.IO) { File.createTempFile("chunk", ".part", scratchDir) }
                    ChunkSender(api, scratch).send(item.source, item.request, chunkBytes) {
                        item.state = UploadState.Sending(it)
                    }
                }
            } catch (e: SecurityException) {
                // The picker's read permission was revoked.
                Result.failure(e)
            } catch (e: IllegalArgumentException) {
                Result.failure(e)
            }
        item.state =
            result.fold(
                onSuccess = { UploadState.Done(it.indexed == true) },
                onFailure = { UploadState.Failed(problemDetail(it)) },
            )
        if (result.getOrNull()?.indexed == true) changes++
    }
}

@Composable
internal fun rememberUploads(connection: DeviceConnection): Uploads {
    val scope = rememberCoroutineScope()
    val cache = LocalContext.current.cacheDir
    val uploads = remember(connection) { Uploads(connection.uploads, scope, cache) }
    LaunchedEffect(uploads) { uploads.refresh() }
    return uploads
}
