package com.ensignenterprises.audio.folders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.ShelfPreferences

/**
 * Whether first-run folder setup is showing. It opens once for an admin while
 * the server has no folders, and stays open while folders are added, until
 * the admin finishes or skips it on this paired server.
 */
internal class FolderSetup(
    private val prefs: ShelfPreferences,
    state: MutableState<Boolean>,
) {
    var open by state
        private set

    val dismissed get() = prefs.getBoolean(DISMISSED, false)

    fun offer() {
        if (!dismissed) open = true
    }

    fun finish() {
        prefs.update(DISMISSED to true)
        open = false
    }

    private companion object {
        const val DISMISSED = "setupDismissed"
    }
}

@Composable
internal fun rememberFolderSetup(
    connection: DeviceConnection,
    folders: LibraryFolders,
): FolderSetup {
    val preferencesFor = LocalPreferences.current
    val open = rememberSaveable(connection) { mutableStateOf(false) }
    val setup =
        remember(connection) {
            FolderSetup(preferencesFor("folders-" + connection.libraryKey), open)
        }
    LaunchedEffect(setup, folders.setupNeeded) {
        if (folders.setupNeeded) setup.offer()
    }
    return setup
}
