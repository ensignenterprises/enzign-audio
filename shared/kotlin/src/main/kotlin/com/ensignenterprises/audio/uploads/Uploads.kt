package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.models.LibraryScan
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.api.models.UploadPolicy
import com.ensignenterprises.audio.api.models.UploadRequest
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.folders.folderRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val SCAN_POLL_MS = 2_000L
private const val BUSY_RELOAD_MS = 10_000L

/** The saved list is long, and what it names twice is not added twice. */
private const val SAVE_EVERY = 50

/** Whether this device may upload, as last read from the server. */
internal sealed interface UploadAccess {
    data object Loading : UploadAccess

    data object Unavailable : UploadAccess

    data class Ready(
        val policy: UploadPolicy,
    ) : UploadAccess
}

/** Holds the upload policy and sends picked files one at a time. */
@Suppress("TooManyFunctions")
internal class Uploads(
    private val api: UploadsApi,
    private val library: LibraryApi,
    private val scope: CoroutineScope,
    val onDevice: Boolean = false,
    private val sender: ChunkSender = ChunkSender(api),
) {
    var access by mutableStateOf<UploadAccess>(UploadAccess.Loading)
        private set
    val items = mutableStateListOf<UploadItem>()
    var counts by mutableStateOf(UploadCounts())
        private set

    /** What was chosen is being looked through. */
    var reading by mutableStateOf(false)
        private set
    var foundNothing by mutableStateOf(false)
        private set

    /** Adding waits because this device is nearly full. */
    var noSpace by mutableStateOf(false)
        private set

    /** Increases after audio is added or deleted, so shelves know to reload. */
    var changes by mutableIntStateOf(0)
        private set
    private var scanId by mutableStateOf<String?>(null)
    private var worker: Job? = null
    private var saved: SavedImports? = null

    private val policy get() = (access as? UploadAccess.Ready)?.policy
    val allowed get() = policy?.allowed == true

    suspend fun refresh() {
        access = folderRequest { api.getUploadPolicy() }.fold({ UploadAccess.Ready(it) }, { UploadAccess.Unavailable })
    }

    fun retry() {
        scope.launch { refresh() }
    }

    /**
     * Goes on with what was left to add when the app closed, and saves what is
     * left from now on. Call it again when the library didn't answer.
     */
    fun resume(imports: SavedImports) {
        if (saved != null) return
        saved = imports
        scope.launch {
            refresh()
            val roots = policy?.folders?.map { it.rootId }
            if (roots == null) {
                saved = null
                return@launch
            }
            imports.restore { left -> items.addAll(0, left.filter { it.request.rootId in roots }) }
            counts = countUploads(items)
            if (counts.total > 0) imports.save(items)
            start()
        }
    }

    /** Adds what [read] finds to the library folder [rootId], also when the page that asked is gone. */
    fun add(
        rootId: String?,
        read: ReadPick,
    ) {
        val folder = policy?.folders?.firstOrNull { it.rootId == rootId } ?: return
        scope.launch {
            reading = true
            foundNothing = false
            try {
                foundNothing = !queue(read(), folder)
            } finally {
                reading = false
            }
        }
    }

    /**
     * Queues what was picked for [folder]. Of a picked folder, that is only the
     * audio; files picked on their own that the library folder doesn't take fail
     * at once. Returns false when there is nothing to add.
     */
    private fun queue(
        pick: AudioPick,
        folder: UploadFolder,
    ): Boolean {
        val policy = policy ?: return false
        val audio = if (pick.folder == null) pick else pick.audio(folder)
        val target = uploadFolders(folder.kind, audio, if (onDevice) ON_DEVICE_FOLDER else UPLOAD_FOLDER)
        items.addAll(
            audio.files.map { file ->
                val name = safeName(file.name)
                val item = UploadItem(file, UploadRequest(folder.rootId, name ?: file.name, file.size, target(file)))
                item.state =
                    when {
                        name == null || extensionOf(name) !in folder.extensions -> UploadState.Refused
                        file.size <= 0 || file.size > policy.maxFileBytes -> UploadState.Refused
                        else -> UploadState.Waiting
                    }
                item
            },
        )
        counts = countUploads(items)
        scope.launch { saved?.save(items) }
        start()
        return audio.files.isNotEmpty()
    }

    /** Audio was deleted from the library inside this app. */
    fun libraryChanged() {
        changes++
    }

    fun clearFinished() {
        items.removeAll { it.finished }
        counts = countUploads(items)
    }

    /** Leaves out what isn't added yet. What was added stays. */
    fun stop() {
        worker?.cancel()
        items.removeAll { !it.finished }
        noSpace = false
        counts = countUploads(items)
        changes++
        scope.launch { saved?.save(items) }
    }

    /** Sends what is waiting, also after [noSpace]. */
    fun start() {
        val policy = policy ?: return
        val last = worker
        if (last?.isActive == true) return
        noSpace = false
        worker =
            scope.launch {
                last?.join()
                sendAll(policy.chunkBytes)
            }
    }

    private suspend fun sendAll(chunkBytes: Int) {
        var unsaved = 0
        while (true) {
            val next = items.firstOrNull { it.state == UploadState.Waiting }
            if (next == null) {
                saved?.save(items)
                // Saving takes a moment, in which more can be added.
                if (items.none { it.state == UploadState.Waiting }) return
                continue
            }
            if (saved?.hasRoom(next.source.size) == false) {
                noSpace = true
                return
            }
            val upload = next.send(sender, chunkBytes)
            if (upload?.scanId != null) {
                scanId = upload.scanId
            } else if (upload != null && upload.existing != true) {
                changes++
            }
            counts = countUploads(items)
            if (++unsaved == SAVE_EVERY) {
                saved?.save(items)
                unsaved = 0
            }
        }
    }

    /** Follows the latest scan. A long import reloads the shelves now and then, not for every song. */
    @Composable
    fun TrackScan() {
        LaunchedEffect(this) {
            snapshotFlow { scanId }.filterNotNull().collect { id ->
                do {
                    delay(SCAN_POLL_MS)
                    val scan = folderRequest { library.getLibraryScan(id) }.getOrNull()
                } while (scan?.state == LibraryScan.State.running)
                if (scanId == id) scanId = null
                changes++
                withTimeoutOrNull(BUSY_RELOAD_MS) { snapshotFlow { counts.busy }.first { !it } }
            }
        }
    }
}

/** The files of a picked folder that [folder] takes, without the hidden ones a Mac leaves on other disks. */
private fun AudioPick.audio(folder: UploadFolder) =
    AudioPick(
        files
            .filter { !it.name.startsWith(".") && extensionOf(it.name) in folder.extensions }
            .sortedBy { (it.folders + it.name).joinToString("/") },
        this.folder,
    )

/** The connection's upload queue, following the scans that index its files. */
@Composable
internal fun rememberUploads(connection: DeviceConnection): Uploads = connection.uploadQueue.also { it.TrackScan() }
