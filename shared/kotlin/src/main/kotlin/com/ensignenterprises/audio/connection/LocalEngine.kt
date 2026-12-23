package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.models.LANConnection
import java.io.File
import java.io.IOException

/** Names the library inside this app wherever a server's ID or data key would go. */
internal const val ON_DEVICE = "this-device"

/**
 * The library engine inside this app, which plays imported files without a
 * server (ADR 0020). Its address and credential change at every start, so they
 * are never saved. Failures are [java.io.IOException]s. Call it off the UI thread.
 */
internal interface LocalEngine {
    /** Starts the engine, or returns the running one's connection. */
    fun open(): LANConnection

    fun close()

    /** Closes the engine and deletes its files, playlists and saved places. */
    fun deleteLibrary()

    /** Finishes a deletion that the app was closed during. */
    fun sweep()
}

/**
 * The on-device library's [folder]. Deleting renames it first, so an app
 * closed midway can never open half a library afterwards.
 */
internal class LibraryFolder(
    val folder: File,
) {
    private val deleted = File(folder.parentFile, folder.name + "-deleted")

    fun delete() {
        sweep()
        if (folder.exists() && !folder.renameTo(deleted)) throw IOException("Could not delete the on-device library")
        sweep()
    }

    fun sweep() {
        if (!deleted.deleteRecursively()) throw IOException("Could not delete the on-device library")
    }
}
