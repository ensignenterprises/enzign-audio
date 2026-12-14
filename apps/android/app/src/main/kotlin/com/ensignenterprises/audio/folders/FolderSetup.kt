package com.ensignenterprises.audio.folders

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.ensignenterprises.audio.connection.DeviceConnection

/**
 * Whether first-run folder setup is showing. It opens once for an admin while
 * the server has no folders, and stays open while folders are added, until
 * the admin finishes or skips it on this paired server.
 */
internal class FolderSetup(
    private val prefs: SharedPreferences,
    state: MutableState<Boolean>,
) {
    var open by state
        private set

    val dismissed get() = prefs.getBoolean(DISMISSED, false)

    fun offer() {
        if (!dismissed) open = true
    }

    fun finish() {
        prefs.edit { putBoolean(DISMISSED, true) }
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
    val context = LocalContext.current.applicationContext
    val open = rememberSaveable(connection) { mutableStateOf(false) }
    val setup =
        remember(connection) {
            FolderSetup(context.getSharedPreferences("folders-" + connection.libraryKey, 0), open)
        }
    LaunchedEffect(setup, folders.setupNeeded) {
        if (folders.setupNeeded) setup.offer()
    }
    return setup
}
