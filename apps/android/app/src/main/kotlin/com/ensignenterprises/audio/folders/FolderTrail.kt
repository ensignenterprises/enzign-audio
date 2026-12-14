package com.ensignenterprises.audio.folders

import androidx.compose.runtime.saveable.listSaver

/** Folders opened in the server folder picker, newest last. */
internal data class FolderTrail(
    val folders: List<String> = emptyList(),
) {
    /** The folder being shown, or null for the starting places. */
    val current get() = folders.lastOrNull()

    fun open(path: String) = FolderTrail(folders + path)

    fun up() = FolderTrail(folders.dropLast(1))
}

internal val trailSaver = listSaver<FolderTrail, String>({ it.folders }, { FolderTrail(it) })
