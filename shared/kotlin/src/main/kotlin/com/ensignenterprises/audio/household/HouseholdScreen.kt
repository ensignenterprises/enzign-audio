package com.ensignenterprises.audio.household

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.Device
import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRole
import kotlinx.coroutines.launch

@Composable
internal fun HouseholdScreen(
    household: Household,
    onClose: () -> Unit,
    shareInvite: (String) -> Unit,
    modifier: Modifier = Modifier,
    shareLabel: String = "Share link",
    protectInvite: @Composable () -> Unit = {},
    backHandler: @Composable (() -> Unit) -> Unit = {},
) {
    val snapshot by household.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    var detailId by remember { mutableStateOf<String?>(null) }
    var invite by remember { mutableStateOf<Profile?>(null) }
    var editor by remember { mutableStateOf<ProfileEditor?>(null) }
    var confirmation by remember { mutableStateOf<HouseholdConfirmation?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<HouseholdError?>(null) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                householdRequest(action).onFailure { error = it.householdError() }
            } finally {
                busy = false
            }
        }
    }

    fun back() {
        error = null
        when {
            invite != null -> invite = null
            detailId != null -> detailId = null
            else -> onClose()
        }
    }

    backHandler(::back)
    LaunchedEffect(household) { run { household.refresh() } }
    val selected = snapshot.profiles.find { it.id == detailId }
    val inviting = invite
    if (inviting != null) {
        protectInvite()
        InviteScreen(household, inviting, ::back, shareInvite, shareLabel, modifier)
        return
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(selected?.displayName ?: "Household", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (selected == null) {
                IconButton(onClick = { editor = ProfileEditor(null) }, enabled = !busy) { Icon(Icons.Default.Add, "New profile") }
            } else {
                IconButton(onClick = { editor = ProfileEditor(selected) }, enabled = !busy) { Icon(Icons.Default.Edit, "Rename") }
                IconButton(
                    onClick = {
                        confirmation =
                            HouseholdConfirmation("Delete ${selected.displayName}?", "Delete") {
                                household.delete(selected)
                                detailId = null
                            }
                    },
                    enabled = !busy,
                ) { Icon(Icons.Default.Delete, "Delete profile") }
            }
        }
        HorizontalDivider()
        error?.let {
            Text(it.message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            if (selected == null) TextButton(onClick = { run { household.refresh() } }) { Text("Refresh") }
        }
        if (busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(12.dp))
        if (selected == null) {
            LazyColumn {
                items(snapshot.profiles, key = Profile::id) { profile ->
                    ProfileListRow(profile, snapshot.devicesFor(profile.id)) { detailId = profile.id }
                }
            }
        } else {
            LazyColumn {
                item {
                    Button(
                        onClick = { invite = selected },
                        enabled = !busy,
                        modifier = Modifier.padding(16.dp),
                    ) { Text("Invite") }
                }
                items(snapshot.devicesFor(selected.id), key = Device::id) { device ->
                    HouseholdDeviceRow(
                        device,
                        enabled = !busy,
                        onApprove = { run { household.approve(device) } },
                        onRemove = {
                            if (device.isPending) {
                                run { household.revoke(device) }
                            } else {
                                confirmation =
                                    HouseholdConfirmation("Revoke access for ${device.name}?", "Revoke") {
                                        household.revoke(device)
                                    }
                            }
                        },
                    )
                }
            }
        }
    }

    editor?.let { editing ->
        ProfileEditorDialog(editing, { editor = null }) { name, role ->
            editor = null
            run {
                if (editing.profile == null) {
                    val profile = household.create(name, role)
                    detailId = profile.id
                    invite = profile
                } else {
                    household.rename(editing.profile, name)
                }
            }
        }
    }
    confirmation?.let { dialog ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(dialog.title) },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    run(dialog.action)
                }) { Text(dialog.label) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ProfileListRow(
    profile: Profile,
    devices: List<Device>,
    open: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = open).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Person, null)
        Text(profile.displayName, Modifier.weight(1f))
        if (profile.role == ProfileRole.admin) Icon(Icons.Default.Lock, "Admin")
        if (devices.any(Device::isPending)) Icon(Icons.Default.Info, "Waiting for approval")
        Icon(Icons.Default.Phone, "Devices")
        Text(devices.size.toString())
    }
    HorizontalDivider()
}

@Composable
internal fun HouseholdDeviceRow(
    device: Device,
    enabled: Boolean,
    onApprove: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (device.isPending) Icons.Default.Info else Icons.Default.Phone, null)
        Column(Modifier.weight(1f)) {
            Text(device.name)
            if (device.isPending) {
                device.fingerprint?.let { Text(it, fontFamily = FontFamily.Monospace) }
            } else {
                Text(device.pairedAt.toLocalDate().toString(), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (device.isPending) {
            IconButton(onClick = onApprove, enabled = enabled) { Icon(Icons.Default.Check, "Approve") }
        }
        IconButton(onClick = onRemove, enabled = enabled) {
            Icon(Icons.Default.Close, if (device.isPending) "Dismiss" else "Revoke")
        }
    }
}

private class ProfileEditor(
    val profile: Profile?,
)

private class HouseholdConfirmation(
    val title: String,
    val label: String,
    val action: suspend () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileEditorDialog(
    editor: ProfileEditor,
    onDismiss: () -> Unit,
    onSave: (String, ProfileRole) -> Unit,
) {
    var name by remember { mutableStateOf(editor.profile?.displayName.orEmpty()) }
    var role by remember { mutableStateOf(editor.profile?.role ?: ProfileRole.member) }
    val valid = name.isNotBlank() && name.none(Char::isISOControl)
    if (editor.profile == null) {
        ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                Text("New profile", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    name,
                    { name = it.take(64) },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Name") },
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(role == ProfileRole.member, { role = ProfileRole.member }, { Text("Member") })
                    FilterChip(role == ProfileRole.admin, { role = ProfileRole.admin }, { Text("Admin") })
                    Button(onClick = { onSave(name, role) }, enabled = valid) { Text("Invite") }
                }
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Rename profile") },
            text = { OutlinedTextField(name, { name = it.take(64) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                Button(onClick = { onSave(name, role) }, enabled = valid) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}
