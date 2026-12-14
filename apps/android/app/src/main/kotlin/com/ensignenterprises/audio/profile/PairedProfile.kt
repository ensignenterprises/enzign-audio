package com.ensignenterprises.audio.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.Me
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.loadLibrary

/** The profile this device acts for, or null until the server answers. */
@Composable
internal fun rememberPairedProfile(connection: DeviceConnection): State<Me?> =
    produceState<Me?>(null, connection) { value = loadLibrary { connection.profiles.getMe() } }

@Composable
internal fun PairedProfileRow(me: Me?) {
    val profile = me?.profile ?: return
    val label = if (profile.role == ProfileRole.admin) R.string.paired_as_admin else R.string.paired_as
    Row(
        Modifier.fillMaxWidth().padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Default.AccountCircle, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(label, profile.displayName), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
