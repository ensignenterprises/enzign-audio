package com.ensignenterprises.audio.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.connection.AwayQualitySetting
import com.ensignenterprises.audio.theme.AppearanceSetting

@Composable
@Suppress("LongParameterList")
internal fun MoreScreen(
    navigate: (Destination) -> Unit,
    owner: Boolean,
    canUpload: Boolean,
    profile: @Composable () -> Unit,
    household: @Composable () -> Unit,
    streaming: List<Destination> = emptyList(),
    handoff: @Composable () -> Unit = {},
    onDevice: Boolean = false,
    connectsAway: Boolean = false,
    updatable: Boolean = false,
) {
    val sections =
        buildMap {
            put(Destination.RECENT, ArchiveIcons.recent)
            put(Destination.TRACKS, Icons.AutoMirrored.Filled.List)
            put(Destination.ARTISTS, Icons.Default.Person)
            put(Destination.SEARCH, Icons.Default.Search)
            put(Destination.FAVORITES, Icons.Default.FavoriteBorder)
            put(Destination.PLAYLISTS, Icons.AutoMirrored.Filled.List)
            if (!onDevice) put(Destination.DOWNLOADS, ArchiveIcons.download)
            if (canUpload) put(Destination.UPLOADS, Icons.Default.Add)
            // Only admins can change what the server indexes.
            if (owner && !onDevice) put(Destination.FOLDERS, Icons.Default.Settings)
            if (updatable) put(Destination.UPDATES, Icons.Default.Refresh)
        }
    LazyColumn {
        item { profile() }
        item { household() }
        // The library inside this app has no other device to hand a queue to.
        if (!onDevice) item { handoff() }
        item { AppearanceSetting() }
        if (connectsAway) item { AwayQualitySetting() }
        sections.forEach { (tab, image) ->
            item {
                Row(
                    Modifier.fillMaxWidth().clickable { navigate(tab) }.padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(image, null)
                    Text(tab.label(onDevice))
                }
            }
        }
        item { ReaderLink { navigate(Destination.READER) } }
        // Each streaming service gets a generic music icon, never its own logo or colours.
        streaming.forEach { page ->
            item {
                Row(
                    Modifier.fillMaxWidth().clickable { navigate(page) }.padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(ArchiveIcons.music, null)
                    Text(page.label)
                }
            }
        }
        item { PrivacyPolicyLink() }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { navigate(Destination.LICENSES) }.padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(Icons.Default.Info, null)
                Text(Destination.LICENSES.label)
            }
        }
    }
}
