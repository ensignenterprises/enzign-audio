package com.ensignenterprises.audio.reader

import android.content.ActivityNotFoundException
import android.content.Context
import com.ensignenterprises.audio.AudioApplication
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import java.io.File

internal class AndroidReader(
    private val context: Context,
) : ReaderPlatform {
    init { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext) }

    override val storage = ReaderStore(context)
    override val cache = File(context.cacheDir, "reader")
    override val narration = (context.applicationContext as AudioApplication).narration
    override val voices = AndroidVoices(context.applicationContext as AudioApplication)

    @Composable
    override fun rememberImport(
        onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (String, java.io.InputStream) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit {
        val picker =
            rememberLauncherForActivityResult(LocalTextPicker()) { uri ->
                if (uri != null) onImport { storage.pick(uri, consume) }
            }
        return {
            try {
                picker.launch(arrayOf("text/plain", "application/epub+zip", "application/pdf"))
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
