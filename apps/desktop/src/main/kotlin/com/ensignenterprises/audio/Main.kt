package com.ensignenterprises.audio

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ensignenterprises.audio.connection.DesktopLibraryEngine
import com.ensignenterprises.audio.connection.onDeviceLibraryFolder
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.controls.DesktopMediaControls
import com.ensignenterprises.audio.controls.platformControls
import com.ensignenterprises.audio.downloads.DownloadPlace
import com.ensignenterprises.audio.library.LibraryScreen
import com.ensignenterprises.audio.library.WithLibraryArtwork
import com.ensignenterprises.audio.library.decodeDesktopCover
import com.ensignenterprises.audio.pairing.ApprovalScreen
import com.ensignenterprises.audio.pairing.DesktopCredentials
import com.ensignenterprises.audio.pairing.HomeOnlyTunnels
import com.ensignenterprises.audio.pairing.LostConnection
import com.ensignenterprises.audio.pairing.PairScreen
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingPanel
import com.ensignenterprises.audio.pairing.PairingRepository
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.message
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.platform.DesktopBack
import com.ensignenterprises.audio.platform.DesktopScreenEffects
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.desktopDataDirectory
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import com.ensignenterprises.audio.playback.PlaybackSession
import com.ensignenterprises.audio.playback.playbackPreferencesKey
import com.ensignenterprises.audio.profile.InviteSharing
import com.ensignenterprises.audio.profile.ProfilePicker
import com.ensignenterprises.audio.profile.rememberProfileMenu
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.theme.ArchiveTheme
import com.ensignenterprises.audio.uploads.DesktopAudioPicker
import com.ensignenterprises.audio.welcome.WelcomeScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import javax.imageio.ImageIO

private const val APP_NAME = "Enzign Archive"
private val icon by lazy {
    BitmapPainter(ImageIO.read(DesktopCredentials::class.java.getResource("/audio.png")).toComposeImageBitmap())
}

fun main() = application {
    val scope = rememberCoroutineScope()
    val playback = remember { MutableStateFlow<DesktopPlaybackEngine?>(null) }
    val directory = remember { desktopDataDirectory() }
    val repository = remember {
        PairingRepository(
            DesktopCredentials(), scope, HomeOnlyTunnels,
            stopPlayback = { connection -> playback.value?.closeFor(connection) },
            engine = DesktopLibraryEngine(onDeviceLibraryFolder()).takeIf { it.available },
            downloads = DownloadPlace(directory.resolve("downloads").toFile()),
            cacheFolder = directory.resolve("cache").toFile(),
        )
    }
    val actions = remember(repository) { PairingActions(repository, scope, "$APP_NAME Desktop") }
    val back = remember { DesktopBack() }
    Window(
        title = APP_NAME,
        icon = icon,
        state = rememberWindowState(width = 960.dp, height = 680.dp),
        onCloseRequest = ::exitApplication,
        onPreviewKeyEvent = { event ->
            when {
                event.key == Key.PageUp || event.key == Key.PageDown ->
                    event.type == KeyEventType.KeyDown && back.turnPage(forward = event.key == Key.PageDown)
                event.key == Key.F && (event.isCtrlPressed || event.isMetaPressed) ->
                    event.type == KeyEventType.KeyDown && back.openSearch()
                event.type != KeyEventType.KeyUp -> false
                event.key == Key.Escape -> back.dispatch()
                else -> back.mediaKey(event.key)
            }
        },
    ) {
        window.minimumSize = Dimension(740, 530)
        val snackbar = remember { SnackbarHostState() }
        DesktopScreenEffects(window, directory, back, notice = { message -> scope.launch { snackbar.showSnackbar(message) } }) {
            ArchiveTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box {
                        DesktopSession(actions, playback)
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }
}

@Composable
internal fun Wordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(icon, null, Modifier.size(44.dp))
        Text(APP_NAME, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DesktopSession(actions: PairingActions, playback: MutableStateFlow<DesktopPlaybackEngine?>) {
    val state by actions.state.collectAsState()
    val narration = LocalReader.current.narration
    LaunchedEffect(playback, narration) {
        platformControls(DesktopMediaControls(this, playback, narration))
    }
    val connection = (state as? PairingState.Connected)?.connection
    DisposableEffect(connection) {
        onDispose { if (connection != null) narration.stopShared() }
    }
    val saved by actions.saved.collectAsState()
    var connecting by remember(saved.activeId) { mutableStateOf(false) }
    var adding by remember(saved.activeId) { mutableStateOf(false) }
    val add = { adding = true }
    when (val session = state) {
        PairingState.Restoring -> PairingPanel(busy = true)
        is PairingState.Unpaired -> {
            val progress by actions.progress.collectAsState()
            if (saved.records.isEmpty() && !connecting && session.reason != LostConnection.STORAGE) {
                WelcomeScreen(
                    onConnect = { connecting = true },
                    onDevice = (actions::openOnDevice).takeIf { actions.playsOnDevice },
                    notice = progress.error ?: session.reason?.message,
                    desktop = true,
                )
            } else {
                val back = if (saved.records.isEmpty() && session.reason != LostConnection.STORAGE) {
                    { connecting = false }
                } else {
                    null
                }
                BackHandler(back != null && !progress.busy) { back?.invoke() }
                PairScreen(actions, session.reason, onBack = back)
            }
        }
        is PairingState.Connected -> key(session.connection) {
            ConnectedLibrary(session.connection, actions, playback, add)
            if (adding) {
                val progress by actions.progress.collectAsState()
                Surface(Modifier.fillMaxSize()) {
                    BackHandler { if (!progress.busy) adding = false }
                    PairScreen(actions, null, onBack = { adding = false }, adding = true)
                }
            }
        }
        is PairingState.AwaitingApproval -> ApprovalScreen(session.fingerprint, { actions.cancelPending(session.connection) }) {
            ProfilePicker(actions, null, add)
        }
    }
}

@Composable
private fun ConnectedLibrary(
    connection: DeviceConnection,
    actions: PairingActions,
    playback: MutableStateFlow<DesktopPlaybackEngine?>,
    add: () -> Unit,
) {
    val preferencesFor = LocalPreferences.current
    val engine = remember(connection) {
        DesktopPlaybackEngine(
            connection,
            preferencesFor("shelf-" + connection.libraryKey),
            preferencesFor(playbackPreferencesKey(connection.libraryKey)),
        )
    }
    val narration = LocalReader.current.narration
    DisposableEffect(engine) {
        narration.attachPlayback(engine)
        playback.value = engine
        onDispose {
            if (playback.compareAndSet(engine, null)) narration.attachPlayback(null)
            engine.close()
        }
    }
    LaunchedEffect(engine) {
        while (isActive) {
            engine.progressUploader.flush()
            engine.plays.log.flush(connection.progress)
            delay(5000)
        }
    }
    val invite = remember {
        InviteSharing(
            share = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) },
            label = "Copy link",
        )
    }
    val menu = rememberProfileMenu(connection, actions, null, invite, add)
    WithLibraryArtwork(connection.library, ::decodeDesktopCover) {
        LibraryScreen(connection, menu, PlaybackSession(engine), engine.sleep, wideNavigation = true, audioPicker = DesktopAudioPicker)
    }
}
