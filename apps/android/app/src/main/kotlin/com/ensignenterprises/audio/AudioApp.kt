package com.ensignenterprises.audio

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.applemusic.AppleMusicScreen
import com.ensignenterprises.audio.applemusic.AppleMusicServices
import com.ensignenterprises.audio.library.LibraryScreen
import com.ensignenterprises.audio.library.WithLibraryArtwork
import com.ensignenterprises.audio.library.decodeAndroidCover
import com.ensignenterprises.audio.pairing.AdminUnlock
import com.ensignenterprises.audio.pairing.ApprovalScreen
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingPanel
import com.ensignenterprises.audio.pairing.PairingScreen
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.PanelAction
import com.ensignenterprises.audio.pairing.message
import com.ensignenterprises.audio.platform.AndroidScreenEffects
import com.ensignenterprises.audio.platform.androidInviteSharing
import com.ensignenterprises.audio.playback.rememberMedia3Session
import com.ensignenterprises.audio.profile.ProfilePicker
import com.ensignenterprises.audio.profile.SavedProfileRows
import com.ensignenterprises.audio.profile.rememberProfileMenu
import com.ensignenterprises.audio.spotify.SpotifyScreen
import com.ensignenterprises.audio.spotify.SpotifyServices
import com.ensignenterprises.audio.streaming.StreamingAccount
import com.ensignenterprises.audio.streaming.StreamingPages
import com.ensignenterprises.audio.theme.ArchiveTheme
import com.ensignenterprises.audio.uploads.AndroidAudioPicker
import com.ensignenterprises.audio.welcome.WelcomeScreen
import com.ensignenterprises.audio.welcome.leavesConnectOnBack
import com.ensignenterprises.audio.welcome.showsWelcome

@Composable
internal fun AudioApp(
    actions: PairingActions,
    spotify: SpotifyServices,
    appleMusic: AppleMusicServices,
    unlock: AdminUnlock,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val state by actions.state.collectAsStateWithLifecycle()
    val spotifyAccount by spotify.session.account.collectAsStateWithLifecycle()
    val appleMusicAccount by appleMusic.session.account.collectAsStateWithLifecycle()
    val streaming =
        StreamingPages(
            spotify =
                if (spotifyAccount == StreamingAccount.Unavailable) null else ({ SpotifyScreen(spotify, it) }),
            appleMusic =
                if (appleMusicAccount == StreamingAccount.Unavailable) null else ({ AppleMusicScreen(appleMusic, it) }),
        )
    var networkPermissionRequested by rememberSaveable { mutableStateOf(false) }
    var networkAccess by remember {
        mutableStateOf(context.localNetworkAccess(activity, networkPermissionRequested))
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            networkPermissionRequested = true
            networkAccess = context.localNetworkAccess(activity, requested = true)
        }
    LifecycleResumeEffect(context) {
        networkAccess = context.localNetworkAccess(activity, networkPermissionRequested)
        onPauseOrDispose { }
    }

    val saved by actions.saved.collectAsStateWithLifecycle()
    val connecting = rememberSaveable(saved.activeId) { mutableStateOf(false) }
    val progress by actions.progress.collectAsStateWithLifecycle()
    BackHandler(enabled = connecting.value) {
        if (leavesConnectOnBack(progress.busy)) connecting.value = false
    }

    AndroidScreenEffects {
        ArchiveTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                when (val current = state) {
                    PairingState.Restoring -> PairingPanel(busy = true)
                    else ->
                        if (showsWelcome(current, connecting.value) && saved.records.isEmpty()) {
                            Welcome(actions, spotifyAccount, appleMusicAccount, streaming) { connecting.value = true }
                        } else if (networkAccess != LocalNetworkAccess.GRANTED && current.online(connecting.value)) {
                            LocalNetworkPanel(networkAccess == LocalNetworkAccess.SETTINGS) {
                                permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                            }
                        } else {
                            PairingContent(current, actions, unlock, streaming, connecting)
                        }
                }
            }
        }
    }
}

@Composable
private fun Welcome(
    actions: PairingActions,
    spotify: StreamingAccount,
    appleMusic: StreamingAccount,
    streaming: StreamingPages,
    onConnect: () -> Unit,
) {
    val state by actions.state.collectAsStateWithLifecycle()
    val progress by actions.progress.collectAsStateWithLifecycle()
    WelcomeScreen(
        onConnect = onConnect,
        onDevice = (actions::openOnDevice).takeIf { actions.playsOnDevice },
        notice = progress.error ?: (state as? PairingState.Unpaired)?.reason?.message,
        spotify = spotify,
        appleMusic = appleMusic,
        spotifyPage = streaming.spotify ?: {},
        appleMusicPage = streaming.appleMusic ?: {},
    )
}

/** The library inside this app never touches the network, but pairing from it does. */
private fun PairingState.online(connecting: Boolean): Boolean {
    val onDevice = this is PairingState.Connected && connection.onDevice
    return connecting || !onDevice
}

@Composable
private fun PairingContent(
    state: PairingState,
    actions: PairingActions,
    unlock: AdminUnlock,
    streaming: StreamingPages,
    connecting: MutableState<Boolean>,
) {
    val saved by actions.saved.collectAsStateWithLifecycle()
    val add = { connecting.value = true }
    when {
        connecting.value ->
            PairingScreen(
                actions,
                (state as? PairingState.Unpaired)?.reason,
                onBack = { connecting.value = false },
            )
        state is PairingState.Unpaired ->
            PairingScreen(actions, state.reason) {
                if (saved.records.isNotEmpty()) SavedProfileRows(actions, unlock, saved)
            }
        state is PairingState.AwaitingApproval ->
            ApprovalScreen(state.fingerprint, onCancel = { actions.cancelPending(state.connection) }) {
                ProfilePicker(actions, unlock, add)
            }
        state is PairingState.Connected ->
            key(state.connection) {
                val context = LocalContext.current
                val invite = remember(context) { androidInviteSharing(context) }
                val menu = rememberProfileMenu(state.connection, actions, unlock, invite, add)
                val timer = (context.applicationContext as AudioApplication).sleepTimer
                var attempt by remember { mutableIntStateOf(0) }
                val playback = rememberMedia3Session(attempt)
                WithLibraryArtwork(state.connection.library, ::decodeAndroidCover) {
                    LibraryScreen(
                        state.connection,
                        menu,
                        playback,
                        timer,
                        retryPlayback = { attempt++ },
                        streaming = streaming,
                        audioPicker = AndroidAudioPicker,
                    )
                }
            }
    }
}

@Composable
private fun LocalNetworkPanel(
    useSettings: Boolean,
    request: () -> Unit,
) {
    val context = LocalContext.current
    val label = if (useSettings) R.string.open_app_settings else R.string.allow_local_network
    PairingPanel(
        message = stringResource(R.string.network_permission),
        primary =
            PanelAction(stringResource(label)) {
                if (useSettings) {
                    val app = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
                } else {
                    request()
                }
            },
    )
}

private enum class LocalNetworkAccess { GRANTED, REQUEST, SETTINGS }

private fun Context.localNetworkAccess(
    activity: Activity?,
    requested: Boolean,
): LocalNetworkAccess {
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN || granted -> LocalNetworkAccess.GRANTED
        requested && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission) ->
            LocalNetworkAccess.SETTINGS
        else -> LocalNetworkAccess.REQUEST
    }
}
