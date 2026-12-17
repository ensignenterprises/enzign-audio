package com.ensignenterprises.audio.profile

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.pairing.AdminUnlock
import com.ensignenterprises.audio.pairing.MAX_SAVED_PAIRINGS
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingIndex
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.SavedPairing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfilePicker(
    actions: PairingActions,
    unlock: AdminUnlock,
    onAdd: () -> Unit,
) {
    val saved by actions.saved.collectAsStateWithLifecycle()
    val progress by actions.progress.collectAsStateWithLifecycle()
    var show by remember { mutableStateOf(false) }
    ListItem(
        leadingContent = { Icon(Icons.Default.AccountCircle, null) },
        trailingContent = { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.saved_profiles)) },
        modifier = Modifier.combinedClickable { show = true },
    ) { Text(saved.active?.displayName ?: stringResource(R.string.saved_profiles)) }
    if (show) {
        ModalBottomSheet(onDismissRequest = { if (!progress.busy) show = false }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                SavedProfileRows(actions, unlock, saved)
                // A refused switch keeps the sheet open, so its reason must show here.
                progress.error?.let {
                    Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                }
                if (saved.records.size >= MAX_SAVED_PAIRINGS) {
                    Text(stringResource(R.string.profile_limit), Modifier.padding(16.dp))
                } else {
                    ListItem(
                        leadingContent = { Icon(Icons.Default.Add, null) },
                        modifier =
                            Modifier.combinedClickable(enabled = !progress.busy) {
                                show = false
                                actions.clearError()
                                onAdd()
                            },
                    ) { Text(stringResource(R.string.add_profile)) }
                }
            }
        }
    } else {
        progress.error?.let {
            Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun SavedProfileRows(
    actions: PairingActions,
    unlock: AdminUnlock,
    saved: PairingIndex,
) {
    val progress by actions.progress.collectAsStateWithLifecycle()
    val state by actions.state.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<SavedPairing?>(null) }
    val removeLabel = stringResource(R.string.remove_profile)
    for (entry in saved.records) {
        val checked = entry.id == saved.activeId && state !is PairingState.Unpaired
        ListItem(
            supportingContent =
                if (saved.spansServers) {
                    {
                        val shortId = entry.serverId.take(SERVER_LABEL_ID_LENGTH)
                        Text(entry.serverLabel ?: stringResource(R.string.remote_server_label, shortId))
                    }
                } else {
                    null
                },
            leadingContent = {
                if (entry.role == ProfileRole.admin) {
                    Icon(Icons.Default.Lock, stringResource(R.string.admin_profile))
                } else {
                    Icon(Icons.Default.AccountCircle, null)
                }
            },
            trailingContent =
                if (checked) {
                    { Icon(Icons.Default.Check, stringResource(R.string.active_profile)) }
                } else {
                    null
                },
            modifier =
                Modifier.combinedClickable(
                    enabled = !progress.busy,
                    onClick = { if (!checked) actions.switchTo(entry.id, unlock) },
                    onLongClickLabel = removeLabel,
                    onLongClick = { removing = entry },
                ),
        ) { Text(entry.displayName ?: stringResource(R.string.unnamed_profile)) }
    }
    removing?.let { entry ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(entry.displayName ?: stringResource(R.string.unnamed_profile)) },
            text = { Text(stringResource(R.string.remove_profile_confirmation)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    actions.remove(entry.id)
                }) { Text(removeLabel) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

private const val SERVER_LABEL_ID_LENGTH = 6
