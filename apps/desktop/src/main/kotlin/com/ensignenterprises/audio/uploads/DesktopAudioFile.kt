package com.ensignenterprises.audio.uploads

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** A chosen file, read from its path. */
internal class DesktopAudioFile(
    private val file: File,
    override val size: Long = file.length(),
    override val folders: List<String> = emptyList(),
) : UploadSource {
    override val name: String = file.name
    override val reference: String get() = file.absolutePath

    override fun open(offset: Long): InputStream {
        // It may have been chosen long ago, before the app was closed.
        if (file.length() != size) throw IOException("The file changed since it was chosen")
        return file.inputStream().let { stream ->
            try {
                stream.channel.position(offset)
                stream
            } catch (error: IOException) {
                stream.close()
                throw error
            }
        }
    }
}

/** Everything inside [root]. Links to other folders are left out, because they can lead back here. */
internal fun audioFolder(root: File): AudioPick {
    val name = root.name.ifEmpty { "Music" }
    val files =
        root
            .walkTopDown()
            .onEnter { it == root || !(it.name.startsWith(".") || Files.isSymbolicLink(it.toPath())) }
            .filter { it.isFile }
            .map { file ->
                val inside = file.parentFile.relativeTo(root).path.split(File.separatorChar).filter { it.isNotEmpty() }
                DesktopAudioFile(file, folders = listOf(name) + inside)
            }.toList()
    return AudioPick(files, root.absolutePath)
}

/** Paths stay readable, so there is nothing to keep. */
internal object DesktopFileAccess : ImportAccess {
    override fun keep(references: Collection<String>) = references.toSet()

    override fun reopen(reference: String, name: String, size: Long) = DesktopAudioFile(File(reference), size)

    override fun release() = Unit
}
