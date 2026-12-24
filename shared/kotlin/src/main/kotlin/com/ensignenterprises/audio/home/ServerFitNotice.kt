package com.ensignenterprises.audio.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.ServerFit
import com.ensignenterprises.audio.connection.message
import com.ensignenterprises.audio.connection.serverFit
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.platform.LocalOpenUri
import com.ensignenterprises.audio.welcome.SERVER_UPDATE_URL

/** Asks the paired server its version once per connection. A server that doesn't answer isn't judged. */
@Composable
internal fun rememberServerFit(connection: DeviceConnection): ServerFit {
    val fit by produceState(ServerFit.OK, connection) {
        value = ServerFit.OK
        if (!connection.onDevice) {
            loadLibrary { connection.system.getSystemInfo() }?.let { value = serverFit(it) }
        }
    }
    return fit
}

/** Shows when the app and the server have drifted apart, and nothing otherwise. */
@Composable
internal fun ServerFitNotice(
    fit: ServerFit,
    owner: Boolean,
) {
    val message = fit.message(owner) ?: return
    val openUri = LocalOpenUri.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(message)
            if (fit == ServerFit.SERVER_TOO_OLD && owner) {
                TextButton(onClick = { openUri(SERVER_UPDATE_URL) }) { Text("How to update") }
            }
        }
    }
}
