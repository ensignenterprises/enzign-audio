package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.InputStream

internal object DesktopAudioPicker : AudioPicker {
    @Composable
    override fun rememberPick(onFiles: (List<UploadSource>) -> Unit): () -> Unit = {
        val dialog = FileDialog(null as Frame?, "Choose audio files", FileDialog.LOAD)
        try {
            dialog.isMultipleMode = true
            dialog.isVisible = true
            val files = dialog.files
            if (files.isNotEmpty()) onFiles(files.map(::DesktopAudioFile))
        } finally {
            dialog.dispose()
        }
    }
}

private class DesktopAudioFile(private val file: File) : UploadSource {
    override val name = file.name
    override val size = file.length()

    override fun open(offset: Long): InputStream =
        file.inputStream().let { stream ->
            try {
                stream.channel.position(offset)
                stream
            } catch (error: java.io.IOException) {
                stream.close()
                throw error
            }
        }
}
