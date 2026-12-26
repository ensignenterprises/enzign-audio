package com.ensignenterprises.audio.applemusic

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.playback.ShuffleIcon

@Composable
internal fun PlayButtons(
    play: () -> Unit,
    shuffle: (() -> Unit)? = null,
) {
    FlowRow(
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(onClick = play) {
            Icon(Icons.Default.PlayArrow, null)
            Text(stringResource(R.string.play), Modifier.padding(start = 8.dp))
        }
        if (shuffle != null) {
            OutlinedButton(onClick = shuffle) {
                Icon(ShuffleIcon, null)
                Text(LibraryText.SHUFFLE, Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
internal fun ArtistRow(
    artist: AppleMusicArtist,
    open: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(artist.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(artist.positions.size.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SongsLoading(
    problem: AppleMusicLoadProblem?,
    retry: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (problem == null) {
            CircularProgressIndicator()
        } else {
            Text(stringResource(problem.message), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = retry) { Text(stringResource(R.string.retry)) }
        }
    }
}

@Composable
internal fun NothingHere(text: Int) =
    Text(stringResource(text), Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
