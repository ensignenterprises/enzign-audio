package com.ensignenterprises.audio.welcome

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.ArchiveIcons
import com.ensignenterprises.audio.pairing.PairingText
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.platform.LocalOpenUri
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.reader.ReaderLibrary
import com.ensignenterprises.audio.reader.ReadingMiniPlayer
import com.ensignenterprises.audio.streaming.StreamingAccount

private const val DISABLED_ROW_ALPHA = 0.5f

private enum class WelcomePage { CHOICES, BOOKS, SPOTIFY, APPLE_MUSIC }

/**
 * What a phone with no paired server shows first. [onConnect] starts the QR pairing
 * flow. [onDevice] opens the library inside this app, or is null in a build without
 * one. The on-phone bookshelf and the streaming services need no server, so they open
 * from here directly; a service this build can't sign in to shows as coming soon.
 */
@Composable
@Suppress("LongParameterList", "LongMethod")
internal fun WelcomeScreen(
    onConnect: () -> Unit,
    onDevice: (() -> Unit)? = null,
    notice: String? = null,
    spotify: StreamingAccount? = StreamingAccount.Unavailable,
    appleMusic: StreamingAccount? = StreamingAccount.Unavailable,
    spotifyPage: @Composable (Modifier) -> Unit = {},
    appleMusicPage: @Composable (Modifier) -> Unit = {},
    bookshelf: (@Composable (Modifier) -> Unit)? = null,
    desktop: Boolean = false,
) {
    var page by rememberSaveable { mutableStateOf(WelcomePage.CHOICES) }
    val narration = LocalReader.current.narration
    LaunchedEffect(narration.openRequest) {
        if (narration.openRequest) page = WelcomePage.BOOKS
    }
    if (page != WelcomePage.CHOICES) {
        BackHandler { page = WelcomePage.CHOICES }
        val inset = Modifier.safeDrawingPadding()
        when (page) {
            WelcomePage.BOOKS -> {
                if (bookshelf != null) {
                    bookshelf(inset)
                } else {
                    ReaderLibrary(
                        inset,
                        onBack =
                            if (desktop) {
                                { page = WelcomePage.CHOICES }
                            } else {
                                null
                            },
                    )
                }
            }
            WelcomePage.SPOTIFY -> spotifyPage(inset)
            else -> appleMusicPage(inset)
        }
        return
    }
    val openUri = LocalOpenUri.current
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = if (desktop) 480.dp else maxWidth)
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WelcomeHeading()
            ReadingMiniPlayer(narration)
            if (notice != null) Text(notice, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(if (desktop) ArchiveIcons.server else ArchiveIcons.qr, contentDescription = null)
                Text(WelcomeText.WELCOME_CONNECT, Modifier.padding(start = 12.dp))
            }
            OnDeviceButton(onDevice, desktop)
            val readerLabel = if (desktop) "Read books on this computer" else WelcomeText.WELCOME_READ_BOOKS
            WelcomeLink(ArchiveIcons.reader, readerLabel) {
                page =
                    WelcomePage.BOOKS
            }
            WelcomeLink(ArchiveIcons.server, WelcomeText.WELCOME_NO_SERVER) {
                openUri(SERVER_INSTALL_URL)
            }
            spotify?.let { StreamingRow(it, SPOTIFY_LABELS) { page = WelcomePage.SPOTIFY } }
            appleMusic?.let { StreamingRow(it, APPLE_MUSIC_LABELS) { page = WelcomePage.APPLE_MUSIC } }
        }
    }
}

@Composable
private fun OnDeviceButton(
    open: (() -> Unit)?,
    desktop: Boolean,
) {
    if (open == null) return
    OutlinedButton(onClick = open, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Icon(ArchiveIcons.music, contentDescription = null)
        val label = if (desktop) WelcomeText.WELCOME_PLAY_ON_COMPUTER else WelcomeText.WELCOME_PLAY_ON_PHONE
        Text(label, Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun WelcomeHeading() {
    Icon(
        ArchiveIcons.mark,
        contentDescription = null,
        modifier = Modifier.size(72.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
    Text(
        PairingText.APP_NAME,
        fontFamily = FontFamily.Serif,
        style = MaterialTheme.typography.headlineLarge,
    )
    Text(
        WelcomeText.WELCOME_TAGLINE,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** A streaming service's labels: coming soon, sign in, and the signed-in library. */
private class StreamingLabels(
    val comingSoon: String,
    val signIn: String,
    val library: String,
)

private val SPOTIFY_LABELS =
    StreamingLabels(
        WelcomeText.WELCOME_SPOTIFY,
        WelcomeText.WELCOME_SPOTIFY_SIGN_IN,
        WelcomeText.WELCOME_SPOTIFY_LIBRARY,
    )
private val APPLE_MUSIC_LABELS =
    StreamingLabels(
        WelcomeText.WELCOME_APPLE_MUSIC,
        WelcomeText.WELCOME_APPLE_MUSIC_SIGN_IN,
        WelcomeText.WELCOME_APPLE_MUSIC_LIBRARY,
    )

@Composable
private fun StreamingRow(
    account: StreamingAccount,
    labels: StreamingLabels,
    open: () -> Unit,
) {
    when (account) {
        StreamingAccount.Unavailable -> ComingSoonRow(labels.comingSoon)
        StreamingAccount.SignedIn -> WelcomeLink(ArchiveIcons.music, labels.library, open)
        else -> WelcomeLink(ArchiveIcons.music, labels.signIn, open)
    }
}

@Composable
private fun WelcomeLink(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Text(label, Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurface)
    }
}

/** A service this build can't use: a generic music icon and a label, never the service's own logo or colours. */
@Composable
private fun ComingSoonRow(label: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(DISABLED_ROW_ALPHA)
            .semantics(mergeDescendants = true) { disabled() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ArchiveIcons.music, contentDescription = null)
        Text(label)
    }
}
