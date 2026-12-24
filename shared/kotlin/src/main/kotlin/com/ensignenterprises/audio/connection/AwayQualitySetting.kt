package com.ensignenterprises.audio.connection

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.platform.LocalPreferences

/** For a pairing that also connects away from home. */
@Composable
internal fun AwayQualitySetting() {
    val preferencesFor = LocalPreferences.current
    val quality = remember(preferencesFor) { AwayQuality(preferencesFor(AwayQuality.STORE)) }
    var saves by remember(quality) { mutableStateOf(quality.savesData) }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(saves, role = Role.Switch) {
                quality.choose(it)
                saves = it
            }.padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text("Save data away from home")
            Text(
                "Lossless songs arrive as 256 kbps AAC when the server has a copy ready. " +
                    "At home you always hear the original.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(saves, onCheckedChange = null)
    }
}
