package com.ensignenterprises.audio.uploads

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract

/**
 * Keeps read access to picked files after a restart. Android allows an app a
 * limited number of these, and a whole folder takes one.
 */
internal class PickedFileAccess(
    private val resolver: ContentResolver,
) : ImportAccess {
    private val held by lazy {
        resolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri }
            .toMutableSet()
    }

    @Synchronized
    override fun keep(references: Collection<String>): Set<String> {
        val byGrant = references.groupBy { grant(Uri.parse(it)) }
        return byGrant.filterKeys { it in held || take(it) }.values.flatten().toSet()
    }

    override fun reopen(
        reference: String,
        name: String,
        size: Long,
    ): UploadSource = PickedFile(resolver, Uri.parse(reference), name, size)

    @Synchronized
    override fun release() {
        // Only this class keeps any.
        for (uri in held) {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The system dropped it already.
            }
        }
        held.clear()
    }

    private fun take(uri: Uri): Boolean {
        if (held.size >= MAX_HELD) return false
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            held.add(uri)
        } catch (_: SecurityException) {
            false
        }
    }

    private companion object {
        /** Below the system's own limit, past which it silently drops the oldest. */
        val MAX_HELD = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 500 else 120

        /** What the user granted: the picked folder for a file inside one, otherwise the file. */
        fun grant(uri: Uri): Uri =
            if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))
            } else {
                uri
            }
    }
}
