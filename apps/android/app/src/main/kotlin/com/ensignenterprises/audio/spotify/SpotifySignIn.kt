package com.ensignenterprises.audio.spotify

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.StreamingAccount

/** What a phone that isn't signed in to Spotify shows: what signing in does, and the button. */
@Composable
internal fun SpotifySignIn(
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
            stringResource(R.string.spotify),
            fontFamily = FontFamily.Serif,
            style = MaterialTheme.typography.headlineMedium,
        )
        if (account == StreamingAccount.Unavailable) {
            Text(stringResource(R.string.spotify_coming_soon), textAlign = TextAlign.Center)
            return@Column
        }
        Text(stringResource(R.string.spotify_explainer), textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.spotify_playback_needs),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        when (account) {
            StreamingAccount.SigningIn ->
                Text(stringResource(R.string.spotify_signing_in), textAlign = TextAlign.Center)
            is StreamingAccount.Failed ->
                Text(
                    stringResource(account.problem.message),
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
            Text(stringResource(R.string.spotify_sign_in))
        }
    }
}

@get:StringRes
internal val SignInProblem.message: Int
    get() =
        when (this) {
            SignInProblem.DENIED -> R.string.spotify_denied
            SignInProblem.NETWORK -> R.string.spotify_network
            SignInProblem.REJECTED -> R.string.spotify_rejected
            SignInProblem.EXPIRED -> R.string.spotify_expired
            SignInProblem.NO_BROWSER, SignInProblem.NEEDS_APP -> R.string.spotify_no_browser
            SignInProblem.STORAGE -> R.string.spotify_storage
        }
