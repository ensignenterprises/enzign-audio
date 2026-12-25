package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.Composable

/** What someone chose: files on their own, or a folder with everything inside. */
internal class AudioPick(
    val files: List<UploadSource>,
    /** Names the chosen folder the same way every time. Null for files chosen on their own. */
    val folder: String? = null,
)

/** Opens the platform's native pickers for audio. */
internal interface AudioPicker {
    /** How to get music onto this device in the first place. Empty where that needs no explaining. */
    val steps: List<String> get() = emptyList()

    @Composable
    fun rememberPick(onPick: (AudioPick) -> Unit): () -> Unit

    /** Large folders take a while to look through, which starts with [onReading]. */
    @Composable
    fun rememberPickFolder(
        onReading: () -> Unit,
        onPick: (AudioPick) -> Unit,
    ): () -> Unit

    /** What the library inside this app still had to add when the app closed. */
    @Composable
    fun rememberSaved(): SavedImports
}
