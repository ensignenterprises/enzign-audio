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
import com.ensignenterprises.audio.household.Household
import com.ensignenterprises.audio.household.HouseholdScreen
import com.ensignenterprises.audio.household.householdRequest
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.library.Library
import com.ensignenterprises.audio.pairing.*
import com.ensignenterprises.audio.playback.PlaybackQueue
import com.ensignenterprises.audio.playback.PlayerBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO

private val icon by lazy {
    BitmapPainter(ImageIO.read(DesktopCredentials::class.java.getResource("/audio.png")).toComposeImageBitmap())
}

fun main() = application {
    val scope = rememberCoroutineScope()
    val playback = remember { AtomicReference<PlaybackQueue?>() }
    val pairing = remember {
        PairingRepository(
            DesktopCredentials(), scope, HomeOnlyTunnels,
            stopPlayback = { connection -> playback.get()?.closeFor(connection) },
        )
    }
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
                    is PairingState.Connected -> key(session.connection) { Home(pairing, session.connection, playback) }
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
private fun Home(
    pairing: PairingRepository,
    connection: DeviceConnection,
    playback: AtomicReference<PlaybackQueue?>,
) {
    val queue = remember { PlaybackQueue(connection) }
    DisposableEffect(queue) {
        playback.set(queue)
        onDispose {
            playback.compareAndSet(queue, null)
            queue.close()
        }
    }
    LaunchedEffect(queue) { platformControls(queue) }
    val household = remember(connection) { Household(connection.profiles, connection.devices) }
    val saved by pairing.saved.collectAsState()
    val snapshot by household.snapshot.collectAsState()
    val isAdmin = saved.active?.role == ProfileRole.admin
    var adding by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }

    LaunchedEffect(more, managing, adding, isAdmin) {
        if (more && !managing && !adding) {
            pairing.refreshActiveProfile()
            while (isActive && isAdmin) {
                householdRequest { household.refreshDevices() }
                delay(5_000)
            }
        }
    }
    if (adding) {
        PairScreen(pairing, null, onBack = { adding = false })
        return
    }
    if (managing && isAdmin) {
        HouseholdScreen(
            household,
            onClose = { managing = false },
            shareInvite = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) },
            shareLabel = "Copy link",
        )
        return
    }

    Column {
        Row(Modifier.fillMaxWidth().padding(24.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { more = !more }) { Text("More") }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            if (more) {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                    DesktopProfilePicker(pairing, onAdd = { adding = true })
                    if (isAdmin) {
                        TextButton(onClick = { managing = true }) {
                            Text("Household")
                            if (snapshot.pendingCount > 0) {
                                Badge(Modifier.padding(start = 8.dp)) { Text(snapshot.pendingCount.toString()) }
                            }
                        }
                    }
                }
            } else {
                Library(connection, queue, Modifier.fillMaxSize())
            }
        }
        PlayerBar(queue)
    }
}
