package com.ensignenterprises.audio.pairing

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.R
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun PairingScreen(
    actions: PairingActions,
    reason: LostConnection?,
    onBack: (() -> Unit)? = null,
    savedProfiles: @Composable () -> Unit = {},
) {
    val progress by actions.progress.collectAsStateWithLifecycle()
    val saved by actions.saved.collectAsStateWithLifecycle()
    val recoverStorage = reason == LostConnection.STORAGE && saved.records.isEmpty()
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var pasteEmpty by remember { mutableStateOf(false) }
    val scanner =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let(actions::pair)
        }
    val prompt = stringResource(R.string.scan_prompt)
    val error =
        progress.error ?: R.string.paste_empty.takeIf { pasteEmpty } ?: reason?.message
    val paste =
        PanelAction(stringResource(R.string.paste_invite)) {
            val text =
                clipboard
                    ?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
            pasteEmpty = text.isNullOrBlank()
            text?.takeIf { it.isNotBlank() }?.let(actions::pair)
        }
    val back = onBack?.let { PanelAction(stringResource(android.R.string.cancel), it) }
    PairingPanel(
        busy = progress.busy,
        message = error?.let { stringResource(it) },
        heading = {
            val title = if (saved.activeId == null) R.string.app_name else R.string.add_profile
            PairingTitle(title)
            savedProfiles()
        },
        secondary = listOfNotNull(paste.takeUnless { recoverStorage }, back),
        primary =
            PanelAction(stringResource(if (recoverStorage) R.string.clear_saved_pairing else R.string.scan_qr)) {
                if (recoverStorage) {
                    actions.forgetUnreadable()
                } else {
                    pasteEmpty = false
                    scanner.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt(prompt)
                            .setBeepEnabled(false)
                            .setOrientationLocked(false),
                    )
                }
            },
    )
}

/** The notice that explains why the phone is no longer paired. */
@get:StringRes
internal val LostConnection.message: Int
    get() =
        when (this) {
            LostConnection.REVOKED -> R.string.pairing_revoked
            LostConnection.STORAGE -> R.string.pairing_storage
            LostConnection.NOT_APPROVED -> R.string.pairing_not_approved
        }

@Composable
internal fun PairingPanel(
    busy: Boolean = false,
    message: String? = null,
    primary: PanelAction? = null,
    secondary: List<PanelAction> = emptyList(),
    heading: @Composable () -> Unit = { PairingTitle(R.string.app_name) },
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        heading()
        if (message != null && !busy) Text(message, textAlign = TextAlign.Center)
        if (busy) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface)
        } else {
            primary?.let {
                OutlinedButton(onClick = it.onClick) {
                    Text(it.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            secondary.forEach {
                TextButton(onClick = it.onClick) {
                    Text(it.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun PairingTitle(
    @StringRes title: Int,
) {
    Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
}

/** A second, quieter choice on a pairing panel. */
internal class PanelAction(
    val label: String,
    val onClick: () -> Unit,
)
