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
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.ensignenterprises.audio.pairing.ApprovalScreen
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingPanel
import com.ensignenterprises.audio.pairing.PairingScreen
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.message
import com.ensignenterprises.audio.spotify.SpotifyScreen
import com.ensignenterprises.audio.spotify.SpotifyServices
import com.ensignenterprises.audio.streaming.StreamingAccount
import com.ensignenterprises.audio.streaming.StreamingPages
import com.ensignenterprises.audio.welcome.WelcomeScreen
import com.ensignenterprises.audio.welcome.leavesConnectOnBack
import com.ensignenterprises.audio.welcome.showsWelcome

@Suppress("MagicNumber")
private val warmColors =
    darkColorScheme(
        primary = Color(0xFFD9A35B),
        onPrimary = Color(0xFF1A1208),
        background = Color(0xFF12100D),
        onBackground = Color(0xFFF1EBE1),
        surface = Color(0xFF1C1915),
        onSurface = Color(0xFFF1EBE1),
        surfaceVariant = Color(0xFF2E2923),
        onSurfaceVariant = Color(0xFFA59C8D),
        outline = Color(0xFF6E6557),
        error = Color(0xFFE58C7A),
    )

@Composable
internal fun AudioApp(
    actions: PairingActions,
    spotify: SpotifyServices,
    appleMusic: AppleMusicServices,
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

    // A saved pairing ends this visit to setup, even while approval is pending.
    val hasPairing = state is PairingState.Connected || state is PairingState.AwaitingApproval
    var connecting by rememberSaveable(hasPairing) { mutableStateOf(false) }
    val progress by actions.progress.collectAsStateWithLifecycle()
    BackHandler(enabled = connecting && state is PairingState.Unpaired) {
        if (leavesConnectOnBack(progress.busy)) connecting = false
    }

    MaterialTheme(colorScheme = warmColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (val current = state) {
                PairingState.Restoring -> PairingPanel(busy = true)
                else ->
                    if (showsWelcome(current, connecting)) {
                        WelcomeScreen(
                            onConnect = { connecting = true },
                            notice = (current as? PairingState.Unpaired)?.reason?.message?.let { stringResource(it) },
                            spotify = spotifyAccount,
                            appleMusic = appleMusicAccount,
                            spotifyPage = streaming.spotify ?: {},
                            appleMusicPage = streaming.appleMusic ?: {},
                        )
                    } else if (networkAccess != LocalNetworkAccess.GRANTED) {
                        LocalNetworkPanel(networkAccess == LocalNetworkAccess.SETTINGS) {
                            permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        }
                    } else {
                        ConnectedContent(current, actions, streaming)
                    }
            }
        }
    }
}

@Composable
private fun ConnectedContent(
    state: PairingState,
    actions: PairingActions,
    streaming: StreamingPages,
) {
    when (state) {
        PairingState.Restoring -> Unit
        is PairingState.Unpaired -> PairingScreen(actions, state.reason)
        is PairingState.AwaitingApproval ->
            ApprovalScreen(state.fingerprint, onCancel = { actions.forget(state.connection) })
        is PairingState.Connected ->
            key(state.connection) {
                val progress by actions.progress.collectAsStateWithLifecycle()
                WithLibraryArtwork(state.connection.library) {
                    LibraryScreen(
                        state.connection,
                        onForget = { actions.forget(state.connection) },
                        forgetFailed = progress.forgetFailed,
                        streaming = streaming,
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
    PairingPanel(
        message = stringResource(R.string.network_permission),
        actionLabel = stringResource(if (useSettings) R.string.open_app_settings else R.string.allow_local_network),
        action = {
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
