package com.ensignenterprises.audio

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.controls.platformControls
import com.ensignenterprises.audio.library.Library
import com.ensignenterprises.audio.pairing.*
import com.ensignenterprises.audio.playback.PlaybackQueue
import com.ensignenterprises.audio.playback.PlayerBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.net.URI
import javax.imageio.ImageIO

private val icon by lazy {
    BitmapPainter(ImageIO.read(DesktopCredentials::class.java.getResource("/audio.png")).toComposeImageBitmap())
}

fun main() = application {
    val scope = rememberCoroutineScope()
    val pairing = remember { PairingRepository(DesktopCredentials(), scope, HomeOnlyTunnels) }
    val state by pairing.state.collectAsState()
    Window(
        title = "Enzign Audio",
        icon = icon,
        state = rememberWindowState(width = 960.dp, height = 680.dp),
        onCloseRequest = ::exitApplication,
    ) {
        window.minimumSize = Dimension(740, 530)
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Color(0xFF95F3C8),
                onPrimary = Color(0xFF10352A),
                surface = Color(0xFF101918),
                surfaceVariant = Color(0xFF20302E),
                onSurfaceVariant = Color(0xFFBBCAC5),
                secondaryContainer = Color(0xFF244D41),
                onSecondaryContainer = Color(0xFFB4FFDD),
                outlineVariant = Color(0xFF334641),
            ),
        ) {
            Surface(Modifier.fillMaxSize()) {
                when (val session = state) {
                    PairingState.Restoring -> Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    is PairingState.Unpaired -> PairScreen(pairing, session.reason)
                    is PairingState.Connected -> key(session.connection) { Home(pairing, session.connection) }
                    // Home pairings are approved at once, and desktop cannot pair over tailcat yet.
                    is PairingState.AwaitingApproval -> Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
            }
        }
    }
}

@Composable
internal fun Wordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(icon, null, Modifier.size(44.dp))
        Text("Enzign Audio", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Home(pairing: PairingRepository, connection: DeviceConnection) {
    val queue = remember { PlaybackQueue(connection) }
    DisposableEffect(queue) { onDispose { queue.close() } }
    LaunchedEffect(queue) { platformControls(queue) }
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth().padding(24.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            Text(connection.record.lan?.let { URI(it.address).host }.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { confirm = true }) { Text("Disconnect") }
        }
        HorizontalDivider()
        Library(connection, queue, Modifier.weight(1f))
        PlayerBar(queue)
    }
    if (confirm) {
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Forget this server?") },
            text = { Text(if (failed) "Couldn’t clear the saved connection. Unlock your keyring and retry."
                else "Playback will stop. You’ll need a new link to reconnect. Revoke the device on your server to remove access.") },
            confirmButton = {
                Button(onClick = { scope.launch {
                    try {
                        pairing.forget(connection)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    }
                } }) { Text("Forget server") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}
