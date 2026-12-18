package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable

/** Opens the platform's native picker for audio files. */
internal interface AudioPicker {
    @Composable
    fun rememberPick(onFiles: (List<UploadSource>) -> Unit): () -> Unit
}
