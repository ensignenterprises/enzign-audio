package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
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

    suspend fun remove(id: Long)

    suspend fun settings(): ReaderSettings

    suspend fun saveSettings(settings: ReaderSettings)
}

internal interface ReaderPlatform {
    val storage: ReaderStorage

    @Composable
    fun rememberImport(
        onImport: (suspend () -> Unit) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit
}

internal val LocalReader = staticCompositionLocalOf<ReaderPlatform> { error("No reader platform") }
