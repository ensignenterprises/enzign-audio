package com.ensignenterprises.audio.updates

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

internal enum class AppUpdate { NONE, AVAILABLE, DOWNLOADING, READY }

/** How this app gets its own new versions (ADR 0027). */
internal interface AppUpdates {
    /** The version that is running. */
    val version: String
    val state: StateFlow<AppUpdate>

    fun check()

    /** Downloads the new version, or restarts into one that is READY. The store asks first. */
    fun start()
}

/** Null where the app can't update itself, as on desktop. */
internal val LocalAppUpdates = staticCompositionLocalOf<AppUpdates?> { null }
