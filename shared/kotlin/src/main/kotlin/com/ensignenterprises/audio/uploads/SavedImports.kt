package com.ensignenterprises.audio.uploads

import androidx.compose.runtime.snapshots.SnapshotStateList
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.UploadRequest
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** The platform's way to read chosen files again after a restart. */
internal interface ImportAccess {
    /** Keeps files readable by their [UploadSource.reference], and returns those the system allows. */
    fun keep(references: Collection<String>): Set<String>

    fun reopen(
        reference: String,
        name: String,
        size: Long,
    ): UploadSource

    /** Nothing is left to add. */
    fun release()
}

/** One file that still has to be added, and where it goes. */
internal data class SavedImport(
    val reference: String,
    val name: String,
    val size: Long,
    val rootId: String,
    val folder: String,
)

internal data class SavedImportList(
    val files: List<SavedImport>,
)

/**
 * Remembers which files are still to be added to the library inside this app,
 * so an import goes on after the app was closed. The list may run behind: the
 * library doesn't store a file twice. [file] is inside the library's folder
 * and goes away with it.
 */
internal class SavedImports(
    private val file: File,
    private val access: ImportAccess,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val freeSpace: (File) -> Long = File::getUsableSpace,
) {
    /** Keeps an older list from being saved after a newer one. */
    private val order = Mutex()
    private var restored = false
    private val adapter = Serializer.moshi.adapter(SavedImportList::class.java)

    suspend fun hasRoom(bytes: Long): Boolean {
        val free = withContext(io) { freeSpace(checkNotNull(file.absoluteFile.parentFile)) }
        return free >= bytes + SPARE_BYTES
    }

    /** Hands over what was left. Nothing is saved before this, or the list would be lost. */
    suspend fun restore(use: (List<UploadItem>) -> Unit) {
        order.withLock {
            use(withContext(io) { read() })
            restored = true
        }
    }

    suspend fun save(items: SnapshotStateList<UploadItem>) {
        order.withLock {
            val left = items.filter { !it.finished }
            if (restored) withContext(io) { write(left) }
        }
    }

    private fun read(): List<UploadItem> =
        try {
            adapter.fromJson(file.readText())?.files.orEmpty().map {
                val source = access.reopen(it.reference, it.name, it.size)
                UploadItem(source, UploadRequest(it.rootId, it.name, it.size, it.folder))
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: JsonDataException) {
            emptyList()
        }

    private fun write(items: List<UploadItem>) {
        try {
            if (items.isEmpty()) {
                file.delete()
                access.release()
                return
            }
            val kept = access.keep(items.mapNotNull { it.source.reference })
            val files = items.filter { it.source.reference in kept }.map(::saved)
            val next = File(file.path + ".new")
            next.writeText(adapter.toJson(SavedImportList(files)))
            Files.move(next.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: IOException) {
            // A full disk, or the library was just deleted. Adding goes on without a saved list.
        }
    }

    private fun saved(item: UploadItem) =
        with(item.request) {
            SavedImport(checkNotNull(item.source.reference), fileName, propertySize, rootId, folder.orEmpty())
        }

    private companion object {
        /** Left free, as downloads do. */
        const val SPARE_BYTES = 200L * 1024 * 1024
    }
}
