package com.ensignenterprises.audio.uploads

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** A folder chosen in the system picker, with everything inside. */
internal class PickedTree(
    private val resolver: ContentResolver,
    private val tree: Uri,
) {
    private class Child(
        val id: String,
        val name: String,
        val isFolder: Boolean,
        val size: Long?,
    )

    private val seen = mutableSetOf<String>()

    /** Reads what the provider lists. Folders it can't open are left out. */
    fun read(): AudioPick {
        seen.clear()
        val root = DocumentsContract.getTreeDocumentId(tree)
        return AudioPick(filesIn(root, listOf(name(root) ?: "Music")), tree.toString())
    }

    private fun filesIn(
        folder: String,
        names: List<String>,
    ): List<UploadSource> {
        // A provider can list a folder in more than one place, even inside itself.
        if (!seen.add(folder)) return emptyList()
        return children(folder).flatMap { child ->
            when {
                child.isFolder && child.name.startsWith(".") -> emptyList()
                child.isFolder -> filesIn(child.id, names + child.name)
                child.size == null -> emptyList()
                else -> {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.id)
                    listOf(PickedFile(resolver, uri, child.name, child.size, names))
                }
            }
        }
    }

    private fun children(folder: String): List<Child> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)) { row ->
            val size = COLUMNS.indexOf(Document.COLUMN_SIZE)
            Child(
                row.getString(COLUMNS.indexOf(Document.COLUMN_DOCUMENT_ID)) ?: return@query null,
                row.getString(COLUMNS.indexOf(Document.COLUMN_DISPLAY_NAME)) ?: return@query null,
                row.getString(COLUMNS.indexOf(Document.COLUMN_MIME_TYPE)) == Document.MIME_TYPE_DIR,
                if (row.isNull(size)) null else row.getLong(size),
            )
        }

    private fun name(id: String): String? =
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id)) { row ->
            row.getString(COLUMNS.indexOf(Document.COLUMN_DISPLAY_NAME))
        }.firstOrNull()

    private fun <T : Any> query(
        uri: Uri,
        read: (Cursor) -> T?,
    ): List<T> {
        val found = mutableListOf<T>()
        try {
            resolver.query(uri, COLUMNS, null, null, null)?.use { rows ->
                while (rows.moveToNext()) read(rows)?.let(found::add)
            }
        } catch (_: SecurityException) {
            // The folder no longer opens to this app.
        } catch (_: IllegalArgumentException) {
            // The provider lost the folder, such as a drive that was unplugged.
        } catch (_: UnsupportedOperationException) {
            // The provider can't list folders.
        }
        return found
    }

    private companion object {
        val COLUMNS =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
            )
    }
}
