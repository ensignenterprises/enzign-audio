package com.ensignenterprises.audio.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** Why nothing is being downloaded although something is waiting. */
internal enum class Hold { NO_CONNECTION, MOBILE_DATA, NO_SPACE, SERVER_TROUBLE }

internal data class DownloadsState(
    val library: SavedLibrary = SavedLibrary(),
    /** The track arriving now and how much of it has. */
    val current: String? = null,
    val received: Long = 0,
    val hold: Hold? = null,
)

/** The saved index and what the pages show of it. Changes happen one at a time and reach the disk first. */
internal class DownloadRecords(
    private val folder: DownloadFolder,
) {
    private val changing = Mutex()
    private val mutableState = MutableStateFlow(DownloadsState(folder.library))
    val state: StateFlow<DownloadsState> = mutableState.asStateFlow()
    val library get() = folder.library

    fun show(change: (DownloadsState) -> DownloadsState) = mutableState.update(change)

    /** Deletes files that no download names. Not during a change, which writes files before it names them. */
    suspend fun sweep() = changing.withLock { withContext(Dispatchers.IO) { folder.sweep() } }

    /** Returns false when it can't be saved, as on a full disk. [first] writes what the change refers to. */
    suspend fun change(
        first: () -> Unit = {},
        edit: (SavedLibrary) -> SavedLibrary,
    ): Boolean =
        changing.withLock {
            val saved =
                withContext(Dispatchers.IO) {
                    try {
                        first()
                        folder.save(edit(folder.library))
                        true
                    } catch (_: IOException) {
                        false
                    }
                }
            show { it.copy(library = folder.library, hold = if (saved) it.hold else Hold.NO_SPACE) }
            saved
        }
}
