package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path

internal class DesktopReader(private val frame: Frame, directory: Path) : ReaderPlatform {
    override val storage: ReaderStorage = DesktopReaderStore(directory)
    override fun narrator(): Narrator = DesktopNarrator()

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
