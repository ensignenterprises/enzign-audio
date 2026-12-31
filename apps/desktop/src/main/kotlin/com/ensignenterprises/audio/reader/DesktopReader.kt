package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path
import java.util.prefs.Preferences

internal class DesktopReader(private val frame: Frame, directory: Path, scope: CoroutineScope) : ReaderPlatform {
    override val voices = DesktopVoices(frame, desktopVoiceStudio(directory.resolveSibling("voices")))
    override val storage: ReaderStorage = DesktopReaderStore(directory)
    override val cache: File = directory.resolve("search").toFile()
    private val preferences = Preferences.userRoot().node("com/ensignenterprises/audio/reader")
    override val narration = ReaderNarration(scope, { desktopNarration(voices.studio) }, savedVoice = preferences.get("voice", null)) { voice ->
        if (voice == null) preferences.remove("voice") else preferences.put("voice", voice)
    }

    @Composable
    override fun rememberImport(onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (String, java.io.InputStream) -> Unit, onUnavailable: () -> Unit): () -> Unit = {
        val dialog = FileDialog(frame, "Import a book", FileDialog.LOAD)
        try {
            dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("txt", "epub", "pdf") }
            dialog.isVisible = true
            val filename = dialog.file
            if (filename != null) {
                val file = File(dialog.directory, filename)
                onImport { file.inputStream().use { consume(file.name, it) } }
            }
        } catch (_: IllegalStateException) {
            onUnavailable()
        } finally {
            dialog.dispose()
        }
    }
}
