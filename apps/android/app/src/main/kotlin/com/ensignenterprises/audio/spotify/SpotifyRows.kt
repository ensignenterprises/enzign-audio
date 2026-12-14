package com.ensignenterprises.audio.spotify

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.ensignenterprises.audio.R

// Spotify's artwork is shown whole: never cropped, covered or tinted, with 4dp corners.
private val ArtworkShape = RoundedCornerShape(4.dp)

/** A playlist, song or album row, with Spotify's own title, artwork and explicit label. */
@Composable
internal fun SpotifyRow(
    item: SpotifyItem,
    play: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = play)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp).clip(ArtworkShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (item.artwork != null) {
                val context = LocalPlatformContext.current
                val artwork = remember(context, item.artwork) {
                    ImageRequest
                        .Builder(context)
                        .data(item.artwork)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .build()
                }
                AsyncImage(artwork, null, Modifier.size(56.dp), contentScale = ContentScale.Fit)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.explicit) ExplicitLabel()
                if (item.subtitle.isNotEmpty()) {
                    Text(
                        item.subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplicitLabel() {
    val label = stringResource(R.string.spotify_explicit)
    Text(
        label.take(1),
        Modifier
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.onSurfaceVariant)
            .padding(horizontal = 4.dp),
        color = MaterialTheme.colorScheme.surface,
        style = MaterialTheme.typography.labelSmall,
    )
}

/** What the Spotify app is playing: artwork, title, artist and Spotify's name, with play and pause only. */
@Composable
internal fun SpotifyNowPlayingBar(
    playing: SpotifyNowPlaying,
    togglePause: () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val artwork = playing.artwork
            Box(Modifier.size(44.dp).clip(ArtworkShape)) {
                if (artwork != null) {
                    Image(artwork.asImageBitmap(), null, Modifier.size(44.dp), contentScale = ContentScale.Fit)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(playing.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.spotify) + " · " + playing.artist,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = togglePause) {
                if (playing.paused) {
                    Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
                } else {
                    Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
                }
            }
        }
    }
}
