package com.ensignenterprises.audio.household

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.Device
import com.ensignenterprises.audio.api.models.Pairing
import com.ensignenterprises.audio.api.models.Profile
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import kotlin.math.floor

@Composable
internal fun InviteScreen(
    household: Household,
    profile: Profile,
    close: () -> Unit,
    share: (String) -> Unit,
    shareLabel: String,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var homeOnly by remember { mutableStateOf(false) }
    var awayAvailable by remember { mutableStateOf(true) }
    var minutes by remember { mutableStateOf(5) }
    var invite by remember { mutableStateOf<Pairing?>(null) }
    var issuedMinutes by remember { mutableStateOf(5) }
    var baseline by remember { mutableStateOf<InviteArrival?>(null) }
    var arrival by remember { mutableStateOf<Device?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    var error by remember { mutableStateOf<HouseholdError?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun perform(action: suspend () -> Unit) {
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

    fun newCode() =
        perform {
            val requestedHome = homeOnly
            val watcher = InviteArrival(profile.id, household.refreshDevices())
            val result = household.invite(profile, requestedHome, minutes)
            now = Instant.now()
            if (!requestedHome && result.homeOnly == true) {
                homeOnly = true
                awayAvailable = false
            }
            arrival = null
            baseline = watcher
            issuedMinutes = if (homeOnly) 5 else minutes
            invite = result
        }

    LaunchedEffect(profile.id) { newCode() }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1_000)
            now = Instant.now()
            if (invite?.expiresAt?.toInstant()?.isAfter(now) == false) invite = null
        }
    }
    LaunchedEffect(baseline) {
        val watcher = baseline ?: return@LaunchedEffect
        while (isActive && arrival == null) {
            delay(3_000)
            householdRequest { household.refreshDevices() }.getOrNull()?.let { devices ->
                watcher.find(devices)?.let {
                    arrival = it
                    invite = null
                }
            }
        }
    }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Default.Close, "Close invite") }
            Icon(Icons.Default.Person, null)
            Text(profile.displayName, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
        }
        error?.let { Text(it.message, color = MaterialTheme.colorScheme.error) }
        val device = arrival
        if (device != null) {
            Icon(Icons.Default.Phone, null, Modifier.size(60.dp))
            Text(device.name, style = MaterialTheme.typography.titleLarge)
            if (device.isPending) {
                device.fingerprint?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            perform {
                                household.approve(device)
                                close()
                            }
                        },
                        enabled = !busy,
                    ) { Text("Approve") }
                    IconButton(
                        onClick = {
                            perform {
                                household.revoke(device)
                                close()
                            }
                        },
                        enabled = !busy,
                    ) { Icon(Icons.Default.Close, "Dismiss") }
                }
            } else {
                Text("Paired")
            }
        } else {
            val current =
                invite?.takeIf {
                    (it.homeOnly == true) == homeOnly && (homeOnly || issuedMinutes == minutes)
                }
            if (current != null) {
                InviteQr(current.link)
            } else if (busy) {
                CircularProgressIndicator()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    homeOnly,
                    { if (!homeOnly) homeOnly = true },
                    { Text("Home only") },
                    enabled = !busy,
                )
                FilterChip(
                    !homeOnly,
                    { if (homeOnly) homeOnly = false },
                    { Text("Home and away") },
                    enabled = awayAvailable && !busy,
                )
            }
            if (!homeOnly) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((duration, label) in listOf(5 to "5m", 60 to "1h", 1440 to "1d")) {
                        FilterChip(
                            minutes == duration,
                            { minutes = duration },
                            { Text(label) },
                            enabled = !busy,
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current != null) {
                    val remaining = Duration.between(now, current.expiresAt.toInstant()).seconds.coerceAtLeast(0)
                    Text(inviteCountdown(remaining), fontFamily = FontFamily.Monospace)
                    IconButton(
                        onClick = {
                            if (current.expiresAt.toInstant().isAfter(Instant.now())) perform { share(current.link) }
                        },
                        enabled = !busy,
                    ) {
                        Icon(Icons.Default.Share, shareLabel)
                    }
                }
                IconButton(::newCode, enabled = !busy) { Icon(Icons.Default.Refresh, "New code") }
            }
        }
    }
}

internal fun inviteCountdown(seconds: Long): String {
    val minutes = seconds / 60
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (minutes < 60) {
        "${minutes.toString().padStart(2, '0')}:$remainder"
    } else {
        "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$remainder"
    }
}

@Composable
private fun InviteQr(link: String) {
    val qr = remember(link) { QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 1, 1) }
    Canvas(Modifier.size(240.dp).semantics { contentDescription = "Pairing QR code" }) {
        drawRect(Color.White)
        val cell = floor(size.minDimension / qr.width)
        val start = floor((size.minDimension - qr.width * cell) / 2)
        for (y in 0 until qr.height) {
            for (x in 0 until qr.width) {
                if (qr[x, y]) drawRect(Color.Black, Offset(start + x * cell, start + y * cell), Size(cell, cell))
            }
        }
    }
}
