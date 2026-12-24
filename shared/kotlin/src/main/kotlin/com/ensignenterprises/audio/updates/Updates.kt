package com.ensignenterprises.audio.updates

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One button for the server and this app. Either can be missing. */
internal class Updates(
    val server: ServerUpdates?,
    val app: AppUpdates?,
    private val scope: CoroutineScope,
) {
    /** Whether there is anything here to update. */
    val possible get() = server != null || app != null

    /**
     * Updates the server first, because older apps keep working with it, and
     * then this app. If the server's update fails, the app stays as it is.
     */
    fun start() {
        scope.launch {
            val offered = server?.snapshot?.value?.offer != null
            if (!offered || server?.install() == true) app?.start()
        }
    }

    fun check() {
        app?.check()
        scope.launch { server?.check() }
    }
}

/** Follows the server's updates while the library is open, for an [owner] of a server. */
@Composable
internal fun rememberUpdates(
    connection: DeviceConnection,
    owner: Boolean,
): Updates {
    val app = LocalAppUpdates.current
    val server =
        remember(connection, owner) {
            if (owner && !connection.onDevice) ServerUpdates(connection.system) else null
        }
    LaunchedEffect(server) { server?.follow() }
    LaunchedEffect(app) { app?.check() }
    return remember(server, app) { Updates(server, app, connection.scope) }
}

@Composable
internal fun Updates.serverSnapshot(): UpdateSnapshot? = server?.snapshot?.collectAsState()?.value

@Composable
internal fun Updates.appState(): AppUpdate = app?.state?.collectAsState()?.value ?: AppUpdate.NONE
