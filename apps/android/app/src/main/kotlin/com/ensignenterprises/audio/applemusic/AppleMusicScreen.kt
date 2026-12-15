package com.ensignenterprises.audio.applemusic

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.StreamingAccount

/**
 * The Apple Music page, reachable with or without a paired server: sign in through the
 * Apple Music app, then the user's library playlists and albums, played by MusicKit here.
 */
@Composable
internal fun AppleMusicScreen(
    services: AppleMusicServices,
    modifier: Modifier = Modifier,
) {
    val session = services.session
    val account by session.account.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val library = services.library
    val playback = services.playback
    if (account == StreamingAccount.SignedIn && library != null && playback != null) {
        AppleMusicLibraryView(library, playback, signOut = {
            playback.stop()
            session.requestSignOut()
        }, modifier = modifier)
    } else {
        AppleMusicSignIn(account, { session.signIn(context) }, modifier)
    }
}

@Composable
private fun AppleMusicSignIn(
    account: StreamingAccount,
    signIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.apple_music),
            fontFamily = FontFamily.Serif,
            style = MaterialTheme.typography.headlineMedium,
        )
        if (account == StreamingAccount.Unavailable) {
            Text(stringResource(R.string.apple_music_coming_soon), textAlign = TextAlign.Center)
            return@Column
        }
        Text(stringResource(R.string.apple_music_explainer), textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.apple_music_needs),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        when (account) {
            StreamingAccount.SigningIn ->
                Text(stringResource(R.string.apple_music_signing_in), textAlign = TextAlign.Center)
            is StreamingAccount.Failed ->
                Text(
                    stringResource(account.problem.appleMusicMessage),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            else -> Unit
        }
        Button(
            onClick = signIn,
            enabled = account == StreamingAccount.SignedOut || account is StreamingAccount.Failed,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(R.string.apple_music_sign_in))
        }
    }
}

@get:StringRes
private val SignInProblem.appleMusicMessage: Int
    get() =
        when (this) {
            SignInProblem.DENIED -> R.string.apple_music_denied
            SignInProblem.NETWORK -> R.string.apple_music_network
            SignInProblem.REJECTED -> R.string.apple_music_rejected
            SignInProblem.EXPIRED -> R.string.apple_music_expired
            SignInProblem.NO_BROWSER, SignInProblem.NEEDS_APP -> R.string.apple_music_needs_app
            SignInProblem.STORAGE -> R.string.apple_music_storage
        }
