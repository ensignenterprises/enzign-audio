package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.reader.voices.VoicePlatform
import java.io.File
import java.io.InputStream

internal interface ReaderStorage {
    suspend fun books(): List<ReaderBook>

    suspend fun import(
        name: String,
        input: InputStream,
    )

    suspend fun document(id: Long): ReaderDocument?

    suspend fun savePosition(
        id: Long,
        position: ReaderPosition,
        opened: Long,
    )

    suspend fun saveMarks(
        id: Long,
        marks: List<EbookMark>,
    )

    suspend fun remove(id: Long)

    suspend fun settings(): ReaderSettings

    suspend fun saveSettings(settings: ReaderSettings)
}

internal interface ReaderPlatform {
    val storage: ReaderStorage

    val narration: ReaderNarration

    val voices: VoicePlatform

    /** For what can be made again from the books. The system may empty it. */
    val cache: File

    @Composable
    fun rememberImport(
        onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (String, java.io.InputStream) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit
}

internal val LocalReader = staticCompositionLocalOf<ReaderPlatform> { error("No reader platform") }
