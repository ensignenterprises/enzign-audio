package com.ensignenterprises.audio.updates

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Offers an update on the home page, or says that one is running. A version
 * that didn't work isn't offered here again, only on the Updates page.
 */
@Composable
internal fun UpdateNotice(
    updates: Updates,
    open: () -> Unit,
) {
    val server = updates.serverSnapshot()
    val app = updates.appState()
    val installing = server?.installing == true
    val offered = server?.offer != null && !server.offerFailed
    val restart = app == AppUpdate.READY && !offered
    val waiting = offered || restart || app == AppUpdate.AVAILABLE
    if (!installing && !waiting) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    installing -> server.headline()
                    restart -> "The new version is downloaded."
                    else -> "A new version is ready."
                },
                Modifier.weight(1f),
            )
            when {
                installing -> TextButton(onClick = open) { Text("Details") }
                restart -> Button(onClick = updates::start) { Text("Restart") }
                else ->
                    Button(
                        onClick = {
                            updates.start()
                            open()
                        },
                    ) { Text("Update") }
            }
        }
    }
}
