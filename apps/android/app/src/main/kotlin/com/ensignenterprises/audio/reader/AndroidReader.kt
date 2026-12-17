package com.ensignenterprises.audio.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

internal class AndroidReader(
    context: Context,
) : ReaderPlatform {
    override val storage = ReaderStore(context)

    @Composable
    override fun rememberImport(
        onImport: (suspend () -> Unit) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit {
        val picker =
            rememberLauncherForActivityResult(LocalTextPicker()) { uri ->
                if (uri != null) onImport { storage.import(uri) }
            }
        return {
            try {
                picker.launch(arrayOf("text/plain"))
            } catch (_: ActivityNotFoundException) {
                onUnavailable()
            }
        }
    }
}

internal class LocalTextPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(
        context: Context,
        input: Array<String>,
    ): Intent = super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
