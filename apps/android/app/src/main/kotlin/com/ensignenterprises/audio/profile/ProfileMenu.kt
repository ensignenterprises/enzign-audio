package com.ensignenterprises.audio.profile

import android.content.Intent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.household.Household
import com.ensignenterprises.audio.household.HouseholdScreen
import com.ensignenterprises.audio.household.householdRequest
import com.ensignenterprises.audio.pairing.AdminUnlock
import com.ensignenterprises.audio.pairing.PairingActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun rememberProfileMenu(
    connection: DeviceConnection,
    actions: PairingActions,
    unlock: AdminUnlock,
    add: () -> Unit,
): ProfileMenu {
    val currentAdd = rememberUpdatedState(add)
    return remember(connection, actions, unlock) {
        ProfileMenu(Household(connection.profiles, connection.devices), actions, unlock) { currentAdd.value() }
    }
}

internal class ProfileMenu(
    private val household: Household,
    private val actions: PairingActions,
    private val unlock: AdminUnlock,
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
        val saved by actions.saved.collectAsStateWithLifecycle()
        if (saved.active?.role != ProfileRole.admin) return
        val snapshot by household.snapshot.collectAsStateWithLifecycle()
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
        ) { Text(stringResource(R.string.household)) }
    }

    @Composable
    fun ShowHousehold(): Boolean {
        val saved by actions.saved.collectAsStateWithLifecycle()
        if (!householdOpen || saved.active?.role != ProfileRole.admin) return false
        val context = LocalContext.current
        val shareTitle = stringResource(R.string.share_invite)
        HouseholdScreen(
            household = household,
            onClose = {
                householdOpen = false
                actions.refreshProfile()
            },
            shareInvite = { link ->
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                context.startActivity(Intent.createChooser(intent, shareTitle))
            },
            modifier = Modifier.safeDrawingPadding(),
            protectInvite = { SecureInvite() },
            backHandler = { back -> BackHandler(onBack = back) },
        )
        return true
    }
}

@Composable
internal fun SecureInvite() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = window?.attributes?.flags?.and(secure) == secure
        window?.addFlags(secure)
        onDispose { if (!alreadySecure) window?.clearFlags(secure) }
    }
}

private const val PENDING_DEVICE_REFRESH_MS = 5_000L
