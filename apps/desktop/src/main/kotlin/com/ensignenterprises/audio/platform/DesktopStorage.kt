package com.ensignenterprises.audio.platform

import com.sun.jna.Platform
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

// Not the app's current name: the installer deletes the folder with that name
// when it upgrades or uninstalls the app.
internal const val WINDOWS_DATA_FOLDER = "Enzign Audio"

internal fun desktopDataDirectory(): Path =
    if (Platform.isWindows()) {
        Path.of(System.getenv("LOCALAPPDATA"), WINDOWS_DATA_FOLDER)
    } else {
        val state = System.getenv("XDG_STATE_HOME")?.let(Path::of)?.takeIf { it.isAbsolute }
            ?: Path.of(System.getProperty("user.home"), ".local", "state")
        state.resolve("enzign-audio")
    }

internal fun writePrivateFile(file: Path, write: (Path) -> Unit) {
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
    try {
        write(temp)
        Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(temp)
    }
}
