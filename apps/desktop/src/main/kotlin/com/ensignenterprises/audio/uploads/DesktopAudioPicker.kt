package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.ensignenterprises.audio.connection.onDeviceLibraryFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser
import javax.swing.UIManager

internal object DesktopAudioPicker : AudioPicker {
    @Composable
    override fun rememberPick(onPick: (AudioPick) -> Unit): () -> Unit = {
        val dialog = FileDialog(null as Frame?, "Choose audio files", FileDialog.LOAD)
        try {
            dialog.isMultipleMode = true
            dialog.isVisible = true
            val files = dialog.files
            if (files.isNotEmpty()) onPick(AudioPick(files.map(::DesktopAudioFile)))
        } finally {
            dialog.dispose()
        }
    }

    @Composable
    override fun rememberPickFolder(onReading: () -> Unit, onPick: (AudioPick) -> Unit): () -> Unit {
        val scope = rememberCoroutineScope()
        return {
            chooseFolder()?.let { folder ->
                onReading()
                scope.launch { onPick(withContext(Dispatchers.IO) { audioFolder(folder) }) }
            }
        }
    }

    @Composable
    override fun rememberSaved(): SavedImports =
        remember { SavedImports(onDeviceLibraryFolder().resolve("adding.json").toFile(), DesktopFileAccess) }

    /** AWT's own dialog chooses folders only on a Mac. */
    private fun chooseFolder(): File? {
        // Only this dialog uses Swing's look, so a missing native one changes nothing else.
        runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        val chooser = JFileChooser()
        chooser.dialogTitle = "Choose a folder of audio"
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }
}
