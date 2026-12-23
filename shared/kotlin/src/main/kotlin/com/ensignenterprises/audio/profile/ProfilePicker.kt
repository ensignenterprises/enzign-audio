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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.library.ArchiveIcons
import com.ensignenterprises.audio.pairing.MAX_SAVED_PAIRINGS
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingIndex
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.pairing.PairingText
import com.ensignenterprises.audio.pairing.ProfileUnlock
import com.ensignenterprises.audio.pairing.SavedPairing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfilePicker(
    actions: PairingActions,
    unlock: ProfileUnlock?,
    onAdd: () -> Unit,
) {
    val saved by actions.saved.collectAsState()
    val progress by actions.progress.collectAsState()
    var show by remember { mutableStateOf(false) }
    ListItem(
        leadingContent = { Icon(Icons.Default.AccountCircle, null) },
        trailingContent = { Icon(Icons.Default.KeyboardArrowDown, PairingText.SAVED_PROFILES) },
        modifier = Modifier.combinedClickable { show = true },
    ) { Text(saved.active?.let { if (it.onDevice) it.title else it.displayName } ?: PairingText.SAVED_PROFILES) }
    if (show) {
        ModalBottomSheet(onDismissRequest = { if (!progress.busy) show = false }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                SavedProfileRows(actions, unlock, saved)
                // A refused switch keeps the sheet open, so its reason must show here.
                progress.error?.let {
                    Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                }
                if (saved.records.size >= MAX_SAVED_PAIRINGS) {
                    Text(PairingText.PROFILE_LIMIT, Modifier.padding(16.dp))
                } else {
                    ListItem(
                        leadingContent = { Icon(Icons.Default.Add, null) },
                        modifier =
                            Modifier.combinedClickable(enabled = !progress.busy) {
                                show = false
                                actions.clearError()
                                onAdd()
                            },
                    ) { Text(PairingText.ADD_PROFILE) }
                    if (actions.playsOnDevice && saved.records.none(SavedPairing::onDevice)) {
                        ListItem(
                            leadingContent = { Icon(ArchiveIcons.music, null) },
                            modifier =
                                Modifier.combinedClickable(
                                    enabled = !progress.busy,
                                    onClick = actions::openOnDevice,
                                ),
                        ) { Text(PairingText.ADD_ON_DEVICE) }
                    }
                }
            }
        }
    } else {
        progress.error?.let {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun SavedProfileRows(
    actions: PairingActions,
    unlock: ProfileUnlock?,
    saved: PairingIndex,
) {
    val progress by actions.progress.collectAsState()
    val state by actions.state.collectAsState()
    var removing by remember { mutableStateOf<SavedPairing?>(null) }
    for (entry in saved.records) {
        val removeLabel = entry.removeLabel
        val checked = entry.id == saved.activeId && state !is PairingState.Unpaired
        LocalProfileRemovalMenu.current(removeLabel, { if (!progress.busy) removing = entry }) {
            ListItem(
                supportingContent =
                    if (saved.spansServers || entry.onDevice) {
                        { Text(entry.place) }
                    } else {
                        null
                    },
                leadingContent = { ProfileIcon(entry) },
                trailingContent =
                    if (checked) {
                        { Icon(Icons.Default.Check, PairingText.ACTIVE_PROFILE) }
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
            ) { Text(entry.title) }
        }
    }
    removing?.let { entry ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(entry.title) },
            text = {
                val onDevice = PairingText.DELETE_ON_DEVICE_CONFIRMATION
                Text(if (entry.onDevice) onDevice else PairingText.REMOVE_PROFILE_CONFIRMATION)
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    actions.remove(entry.id)
                }) { Text(entry.removeLabel) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(PairingText.CANCEL) }
            },
        )
    }
}

@Composable
private fun ProfileIcon(entry: SavedPairing) {
    when {
        entry.onDevice -> Icon(ArchiveIcons.music, null)
        entry.role == ProfileRole.admin -> Icon(Icons.Default.Lock, PairingText.ADMIN_PROFILE)
        else -> Icon(Icons.Default.AccountCircle, null)
    }
}

/** Where the profile's library is. */
private val SavedPairing.place
    get() =
        if (onDevice) {
            PairingText.ON_DEVICE_HINT
        } else {
            serverLabel ?: PairingText.REMOTE_SERVER_LABEL.format(serverId.take(SERVER_LABEL_ID_LENGTH))
        }

private val SavedPairing.title
    get() = if (onDevice) PairingText.ON_DEVICE_LIBRARY else displayName ?: PairingText.UNNAMED_PROFILE

private val SavedPairing.removeLabel
    get() = if (onDevice) PairingText.DELETE_ON_DEVICE else PairingText.REMOVE_PROFILE

private const val SERVER_LABEL_ID_LENGTH = 6
