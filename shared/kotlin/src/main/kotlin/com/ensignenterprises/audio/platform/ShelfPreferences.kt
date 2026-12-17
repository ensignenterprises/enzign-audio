package com.ensignenterprises.audio.platform

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow

/** Small, private settings and listening records. An update commits all of its keys together. */
internal interface ShelfPreferences {
    val keys: Set<String>

    /** Emits when collection starts and after updates from any writer to this store. */
    val changes: Flow<Unit>

    fun <T> read(block: ShelfPreferences.() -> T): T = block()

    fun getString(
        key: String,
        default: String?,
    ): String?

    fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean

    fun getLong(
        key: String,
        default: Long,
    ): Long

    fun getFloat(
        key: String,
        default: Float,
    ): Float

    fun update(vararg values: Pair<String, Any?>)
}

internal val LocalPreferences =
    staticCompositionLocalOf<(String) -> ShelfPreferences> {
        error("No preferences provider")
    }
