package com.ensignenterprises.audio.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.household.Household
import com.ensignenterprises.audio.household.HouseholdScreen
import com.ensignenterprises.audio.household.householdRequest
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingText
import com.ensignenterprises.audio.pairing.ProfileUnlock
import com.ensignenterprises.audio.platform.BackHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun rememberProfileMenu(
    connection: DeviceConnection,
    actions: PairingActions,
    unlock: ProfileUnlock?,
    invite: InviteSharing,
    add: () -> Unit,
): ProfileMenu {
    val currentAdd = rememberUpdatedState(add)
    return remember(connection, actions, unlock, invite) {
        ProfileMenu(Household(connection.profiles, connection.devices), actions, unlock, invite) { currentAdd.value() }
    }
}

internal class ProfileMenu(
    private val household: Household,
    private val actions: PairingActions,
    private val unlock: ProfileUnlock?,
    private val invite: InviteSharing,
    private val add: () -> Unit,
) {
    private var householdOpen by mutableStateOf(false)

    @Composable
    fun Picker() {
        LaunchedEffect(actions) { actions.refreshProfile() }
        ProfilePicker(actions, unlock, add)
    }

    @Composable
    fun HouseholdLink() {
        val saved by actions.saved.collectAsState()
        if (saved.active?.role != ProfileRole.admin) return
        val snapshot by household.snapshot.collectAsState()
        LaunchedEffect(household) {
            while (isActive) {
                householdRequest { household.refreshDevices() }
                delay(PENDING_DEVICE_REFRESH_MS)
            }
        }
        ListItem(
            leadingContent = { Icon(Icons.Default.Person, null) },
            trailingContent =
                if (snapshot.pendingCount > 0) {
                    { Badge { Text(snapshot.pendingCount.toString()) } }
                } else {
                    null
                },
            modifier = Modifier.clickable { householdOpen = true },
        ) { Text(PairingText.HOUSEHOLD) }
    }

    @Composable
    fun ShowHousehold(): Boolean {
        val saved by actions.saved.collectAsState()
        if (!householdOpen || saved.active?.role != ProfileRole.admin) return false
        HouseholdScreen(
            household = household,
            onClose = {
                householdOpen = false
                actions.refreshProfile()
            },
            shareInvite = invite.share,
            shareLabel = invite.label,
            modifier = Modifier.safeDrawingPadding(),
            protectInvite = invite.protect,
            backHandler = { back -> BackHandler(onBack = back) },
        )
        return true
    }
}

private const val PENDING_DEVICE_REFRESH_MS = 5_000L
