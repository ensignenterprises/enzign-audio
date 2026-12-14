package com.ensignenterprises.audio.spotify

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.streaming.StreamingAccount
import kotlinx.coroutines.launch

/**
 * The Spotify page, reachable with or without a paired server: sign in, then the user's
 * Spotify library, played through the Spotify app.
 */
@Composable
internal fun SpotifyScreen(
    services: SpotifyServices,
    modifier: Modifier = Modifier,
) {
    val session = services.session
    val account by session.account.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Coming back from the browser without an answer means the sign-in was abandoned.
    LifecycleResumeEffect(session) {
        session.browserReturned()
        onPauseOrDispose { }
    }
    if (account == StreamingAccount.SignedIn) {
        SpotifyLibraryView(
            library = services.library,
            player = rememberSpotifyPlayer(services),
            signOut = { scope.launch { session.signOut() } },
            modifier = modifier,
        )
    } else {
        SpotifySignIn(account, { session.signIn(context) }, modifier)
    }
}

/** An App Remote player for as long as the library is on screen; leaving it lets go of the Spotify app. */
@Composable
private fun rememberSpotifyPlayer(services: SpotifyServices): SpotifyPlayer? {
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val player =
        remember(activity, services) {
            val config = services.config
            if (activity == null || config == null) null else AppRemotePlayer(activity, config, services.audible, scope)
        }
    DisposableEffect(player) { onDispose { player?.close() } }
    return player
}
