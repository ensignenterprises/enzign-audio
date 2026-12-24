package com.ensignenterprises.audio.updates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.ServerUpdate
import com.ensignenterprises.audio.platform.LocalOpenUri
import com.ensignenterprises.audio.welcome.SERVER_UPDATE_URL

/** The versions of the server and this app, and one button to update both. */
@Composable
internal fun UpdatesScreen(updates: Updates) {
    val server = updates.serverSnapshot()
    val app = updates.appState()
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (server != null) ServerCard(server, updates::retryServer)
        updates.app?.let { AppCard(it.version, app) }
        when {
            server?.installing == true -> Unit
            server?.offered == true || app == AppUpdate.AVAILABLE ->
                Button(onClick = updates::start, Modifier.fillMaxWidth()) { Text("Update") }
            app == AppUpdate.READY ->
                Button(onClick = updates::start, Modifier.fillMaxWidth()) { Text("Restart to finish") }
            else ->
                OutlinedButton(onClick = updates::check, Modifier.fillMaxWidth(), enabled = server?.busy != true) {
                    Text("Check for updates")
                }
        }
    }
}

@Composable
private fun ServerCard(
    server: UpdateSnapshot,
    retry: () -> Unit,
) {
    val openUri = LocalOpenUri.current
    UpdateCard("Server", server.update?.currentVersion) {
        Text(server.headline())
        if (server.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (server.offer != null) {
            Text(
                "The server backs itself up first and is away for a minute or two.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        server.setback()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (server.offerFailed) TextButton(onClick = retry) { Text("Try it again") }
        if (!server.supported || server.update?.state == ServerUpdate.State.off) {
            TextButton(onClick = { openUri(SERVER_UPDATE_URL) }) { Text("How to turn it on") }
        }
    }
}

@Composable
private fun AppCard(
    version: String,
    state: AppUpdate,
) {
    UpdateCard("This app", version) {
        Text(
            when (state) {
                AppUpdate.NONE -> "No new version is waiting."
                AppUpdate.AVAILABLE -> "A new version is ready."
                AppUpdate.DOWNLOADING -> "Downloading the new version…"
                AppUpdate.READY -> "The new version is downloaded."
            },
        )
        if (state == AppUpdate.DOWNLOADING) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun UpdateCard(
    title: String,
    version: String?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (version != null) Text("Version $version", color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}
