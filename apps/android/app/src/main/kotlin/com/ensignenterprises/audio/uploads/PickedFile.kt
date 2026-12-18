package com.ensignenterprises.audio.uploads

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream

/** A file chosen in the system picker, read through its content URI. */
internal class PickedFile(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val name: String,
    override val size: Long,
) : UploadSource {
    override fun open(offset: Long): InputStream {
        val input = resolver.openInputStream(uri) ?: throw IOException("The file can no longer be read")
        var skipped = 0L
        while (skipped < offset) {
            val n = input.skip(offset - skipped)
            if (n <= 0) {
                input.close()
                throw IOException("The file is shorter than it said")
            }
            skipped += n
        }
        return input
    }

    companion object {
        /** Reads the picked file's name and size, or null if the provider hides them. */
        fun of(
            resolver: ContentResolver,
            uri: Uri,
        ): PickedFile? =
            resolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { row ->
                    if (!row.moveToFirst()) return null
                    val name = row.getString(0) ?: return null
                    val size = if (row.isNull(1)) return null else row.getLong(1)
                    PickedFile(resolver, uri, name, size)
                }
    }
}
