package com.ensignenterprises.audio.pairing

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
        progress.error ?: stringResource(R.string.paste_empty).takeIf { pasteEmpty } ?: reason?.message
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
        message = error,
        heading = {
            val title = if (saved.activeId == null) R.string.app_name else R.string.add_profile
            PairingTitle(stringResource(title))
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
