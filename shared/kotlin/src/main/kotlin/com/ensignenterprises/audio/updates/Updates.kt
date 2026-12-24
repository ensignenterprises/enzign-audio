package com.ensignenterprises.audio.updates

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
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
     * then this app. If the server's update fails, the app stays as it is. A
     * version that already failed on the server doesn't hold up the app.
     */
    fun start() {
        val pending = server?.takeIf { it.snapshot.value.offered }
        if (pending == null) app?.start() else scope.launch { pending.installThenApp() }
    }

    /** Tries a version again that failed on the server. */
    fun retryServer() {
        scope.launch { server?.install() }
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
            connection.updates.takeIf { owner && !connection.onDevice }
        }
    LaunchedEffect(server) { server?.follow() }
    LaunchedEffect(app) { app?.check() }
    // The app's updater belongs to the screen that shows now, not to the one
    // where the server's update began.
    LaunchedEffect(server, app) {
        server?.appDue?.first { it } ?: return@LaunchedEffect
        server.appStarted()
        app?.start()
    }
    return remember(server, app) { Updates(server, app, connection.scope) }
}

@Composable
internal fun Updates.serverSnapshot(): UpdateSnapshot? = server?.snapshot?.collectAsState()?.value

@Composable
internal fun Updates.appState(): AppUpdate = app?.state?.collectAsState()?.value ?: AppUpdate.NONE
