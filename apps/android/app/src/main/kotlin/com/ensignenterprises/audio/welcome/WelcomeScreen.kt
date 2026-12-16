package com.ensignenterprises.audio.welcome

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.reader.ReaderLibrary
import com.ensignenterprises.audio.streaming.StreamingAccount

private const val DISABLED_ROW_ALPHA = 0.5f

private enum class WelcomePage { CHOICES, BOOKS, SPOTIFY, APPLE_MUSIC }

/**
 * What a phone with no paired server shows first. [onConnect] starts the QR pairing
 * flow. The on-phone bookshelf and the streaming services need no server, so they open
 * from here directly; a service this build can't sign in to shows as coming soon.
 */
@Composable
@Suppress("LongParameterList")
internal fun WelcomeScreen(
    onConnect: () -> Unit,
    notice: String? = null,
    spotify: StreamingAccount = StreamingAccount.Unavailable,
    appleMusic: StreamingAccount = StreamingAccount.Unavailable,
    spotifyPage: @Composable (Modifier) -> Unit = {},
    appleMusicPage: @Composable (Modifier) -> Unit = {},
    bookshelf: @Composable (Modifier) -> Unit = { ReaderLibrary(it) },
) {
    var page by rememberSaveable { mutableStateOf(WelcomePage.CHOICES) }
    if (page != WelcomePage.CHOICES) {
        BackHandler { page = WelcomePage.CHOICES }
        val inset = Modifier.safeDrawingPadding()
        when (page) {
            WelcomePage.BOOKS -> bookshelf(inset)
            WelcomePage.SPOTIFY -> spotifyPage(inset)
            else -> appleMusicPage(inset)
        }
        return
    }
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(
            modifier =
                Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painterResource(R.drawable.ic_welcome_mark),
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.app_name),
                fontFamily = FontFamily.Serif,
                style = MaterialTheme.typography.headlineLarge,
            )
            Text(
                stringResource(R.string.welcome_tagline),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (notice != null) Text(notice, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(painterResource(R.drawable.ic_welcome_qr), contentDescription = null)
                Text(stringResource(R.string.welcome_connect), Modifier.padding(start = 12.dp))
            }
            WelcomeLink(R.drawable.ic_nav_reader, R.string.welcome_read_books) { page = WelcomePage.BOOKS }
            WelcomeLink(R.drawable.ic_welcome_server, R.string.welcome_no_server) { openServerInstall(context) }
            StreamingRow(spotify, SPOTIFY_LABELS) { page = WelcomePage.SPOTIFY }
            StreamingRow(appleMusic, APPLE_MUSIC_LABELS) { page = WelcomePage.APPLE_MUSIC }
        }
    }
}

/** A streaming service's labels: coming soon, sign in, and the signed-in library. */
private class StreamingLabels(
    @param:StringRes val comingSoon: Int,
    @param:StringRes val signIn: Int,
    @param:StringRes val library: Int,
)

private val SPOTIFY_LABELS =
    StreamingLabels(R.string.welcome_spotify, R.string.welcome_spotify_sign_in, R.string.welcome_spotify_library)
private val APPLE_MUSIC_LABELS =
    StreamingLabels(
        R.string.welcome_apple_music,
        R.string.welcome_apple_music_sign_in,
        R.string.welcome_apple_music_library,
    )

@Composable
private fun StreamingRow(
    account: StreamingAccount,
    labels: StreamingLabels,
    open: () -> Unit,
) {
    when (account) {
        StreamingAccount.Unavailable -> ComingSoonRow(labels.comingSoon)
        StreamingAccount.SignedIn -> WelcomeLink(R.drawable.ic_welcome_music, labels.library, open)
        else -> WelcomeLink(R.drawable.ic_welcome_music, labels.signIn, open)
    }
}

@Composable
private fun WelcomeLink(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(label), Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurface)
    }
}

/** A service this build can't use: a generic music icon and a label, never the service's own logo or colours. */
@Composable
private fun ComingSoonRow(
    @StringRes label: Int,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(DISABLED_ROW_ALPHA)
            .semantics(mergeDescendants = true) { disabled() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_welcome_music), contentDescription = null)
        Text(stringResource(label))
    }
}

private fun openServerInstall(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SERVER_INSTALL_URL)))
    } catch (_: ActivityNotFoundException) {
        // No browser on this phone; nothing else can show the page.
    }
}
