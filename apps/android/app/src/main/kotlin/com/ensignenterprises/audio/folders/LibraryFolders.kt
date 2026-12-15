package com.ensignenterprises.audio.folders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.api.models.LibraryRootRequest
import com.ensignenterprises.audio.api.models.LibraryScan
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Outcome of the last folder change, shown under the folder list. */
internal sealed interface FolderNotice {
    data object ScanStarted : FolderNotice

    data object FullUnavailable : FolderNotice

    /** The folder was saved, but the scan to index it did not start. */
    data object SavedScanNotStarted : FolderNotice

    data object Failed : FolderNotice

    data class Server(
        val detail: String,
    ) : FolderNotice
}

private const val SCAN_POLL_MS = 2_000L

/** What a successful add reports, depending on whether its scan started. */
internal fun addNotice(scan: Result<LibraryScan>): FolderNotice =
    if (scan.isSuccess) FolderNotice.ScanStarted else FolderNotice.SavedScanNotStarted

/** A finished change: its notice and the scan to wait for, if any. */
private class Outcome(
    val notice: FolderNotice?,
    val scan: LibraryScan? = null,
)

/** Holds the server's library folders for an admin and applies changes. */
internal class LibraryFolders(
    private val api: LibraryApi,
    private val scope: CoroutineScope,
) {
    var access by mutableStateOf<FolderAccess>(FolderAccess.Loading)
        private set
    private var scanWatcher: Job? = null
    var latestScan by mutableStateOf<LibraryScan?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<FolderNotice?>(null)
        private set

    /** Increases after folders change, so shelves know to reload. */
    var changes by mutableIntStateOf(0)
        private set

    /** Only a confirmed admin sees folder settings; members never do. */
    val isOwner get() = access is FolderAccess.Owner
    val setupNeeded get() = (access as? FolderAccess.Owner)?.list?.setupNeeded == true
    val roots get() = (access as? FolderAccess.Owner)?.list?.roots.orEmpty()

    suspend fun refresh() {
        access = folderAccess(folderRequest { api.listLibraryRoots() })
    }

    fun retry() {
        scope.launch { refresh() }
    }

    /** Checks again after a failed check, for example when More opens. */
    suspend fun refreshIfUnavailable() {
        if (access == FolderAccess.Unavailable) refresh()
    }

    fun add(
        path: String,
        kind: LibraryKind,
    ) = change {
        api.addLibraryRoot(LibraryRootRequest(path, kind))
        // Adding started a scan or queued one; this joins the running scan.
        val scan = folderRequest { api.startLibraryScan() }
        Outcome(addNotice(scan), scan.getOrNull())
    }

    fun remove(root: LibraryRoot) =
        change {
            api.removeLibraryRoot(root.id)
            Outcome(null)
        }

    fun rescan() = change { Outcome(FolderNotice.ScanStarted, api.startLibraryScan()) }

    fun measureMusic() =
        change {
            val scan = api.startLibraryScan(full = true)
            val message = if (scan.full == true) FolderNotice.ScanStarted else FolderNotice.FullUnavailable
            Outcome(message, scan)
        }

    /** Reloads shelves once the scan has finished, so they show what it found. */
    private suspend fun awaitScan(started: LibraryScan) {
        var scan = started
        latestScan = started
        while (scan.state == LibraryScan.State.running) {
            delay(SCAN_POLL_MS)
            val result = folderRequest { api.getLibraryScan(scan.id) }
            if (latestScan?.id != started.id) return
            latestScan = result.getOrNull()
            scan = latestScan ?: break
        }
        if (notice == FolderNotice.ScanStarted) {
            notice = if (latestScan == null) FolderNotice.Failed else null
        }
        changes++
    }

    private fun change(request: suspend () -> Outcome) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            val result = folderRequest { request() }
            notice =
                result.fold(
                    onSuccess = { it.notice },
                    onFailure = { error ->
                        problemDetail(error)?.let { FolderNotice.Server(it) } ?: FolderNotice.Failed
                    },
                )
            if (result.isSuccess) changes++
            refresh()
            busy = false
            result.getOrNull()?.scan?.let { scan ->
                scanWatcher?.cancel()
                scanWatcher = scope.launch { awaitScan(scan) }
            }
        }
    }
}

@Composable
internal fun rememberLibraryFolders(connection: DeviceConnection): LibraryFolders {
    val scope = rememberCoroutineScope()
    val folders = remember(connection) { LibraryFolders(connection.library, scope) }
    LaunchedEffect(folders) { folders.refresh() }
    return folders
}
