package com.ensignenterprises.audio.connection

import java.io.File
import java.io.IOException

/** When this app last changed a server's library. It is a file, so that it also counts after a restart. */
internal class ChangeMark(
    private val file: File,
) {
    fun set() {
        try {
            file.parentFile?.mkdirs()
            file.createNewFile()
            file.setLastModified(System.currentTimeMillis())
        } catch (_: IOException) {
            // The lists show once more as they were, and then as they are.
        }
    }

    /** Whether the server confirmed a list after the last change. Pictures don't change with it. */
    fun allows(saved: SavedResponse) = saved.type.startsWith("image/") || saved.checkedAt >= file.lastModified()
}
