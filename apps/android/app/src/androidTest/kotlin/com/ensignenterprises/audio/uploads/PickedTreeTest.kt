package com.ensignenterprises.audio.uploads

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException

/** Reads a synthetic folder the way the system picker hands one over. */
class PickedTreeTest {
    private val documents = FakeDocuments()
    private val resolver = ContentResolver.wrap(documents)
    private val tree = DocumentsContract.buildTreeDocumentUri("synthetic.documents", "root")

    @Test
    fun readsEveryFolderOnceWithItsNames() {
        documents.folder("root", "Music", "album", "hidden", "song", "unknown")
        documents.folder("album", "Album: one", "track", "root")
        documents.folder("hidden", ".thumbnails", "secret")
        documents.file("song", "Loose.mp3", 4)
        documents.file("track", "01.mp3", 5)
        documents.file("secret", "secret.mp3", 6)
        documents.file("unknown", "Unknown size.mp3", null)
        val pick = PickedTree(resolver, tree).read()
        assertEquals(tree.toString(), pick.folder)
        assertEquals(
            mapOf("Loose.mp3" to listOf("Music"), "01.mp3" to listOf("Music", "Album: one")),
            pick.files.associate { it.name to it.folders },
        )
    }

    @Test
    fun aFolderThatCannotBeListedIsEmpty() {
        assertEquals(0, PickedTree(resolver, tree).read().files.size)
    }

    @Test
    fun readsAChosenFileAgainUnlessItChanged() {
        documents.folder("root", "Music", "song")
        documents.file("song", "Song.mp3", 4)
        val reference =
            PickedTree(resolver, tree)
                .read()
                .files
                .single()
                .reference
        val again = PickedFileAccess(resolver).reopen(checkNotNull(reference), "Song.mp3", 4)
        assertArrayEquals(byteArrayOf(2, 3), again.open(2).use { it.readBytes() })
        documents.file("song", "Song.mp3", 5)
        assertThrows(IOException::class.java) { again.open(0) }
    }

    private class FakeDocuments : ContentProvider() {
        private class Entry(
            val name: String,
            val size: Long?,
            val children: List<String>?,
        ) {
            val type get() = if (children == null) "audio/mpeg" else Document.MIME_TYPE_DIR
        }

        private val entries = mutableMapOf<String, Entry>()

        fun folder(
            id: String,
            name: String,
            vararg children: String,
        ) {
            entries[id] = Entry(name, null, children.toList())
        }

        fun file(
            id: String,
            name: String,
            size: Long?,
        ) {
            entries[id] = Entry(name, size, null)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns = checkNotNull(projection)
            val id = DocumentsContract.getDocumentId(uri)
            val asked = entries[id] ?: throw IllegalArgumentException("Missing folder")
            val ids = if (uri.lastPathSegment == "children") checkNotNull(asked.children) else listOf(id)
            return MatrixCursor(columns).apply {
                for (each in ids) {
                    val entry = entries.getValue(each)
                    val row = newRow()
                    for (column in columns) {
                        row.add(
                            when (column) {
                                Document.COLUMN_DOCUMENT_ID -> each
                                Document.COLUMN_DISPLAY_NAME -> entry.name
                                Document.COLUMN_MIME_TYPE -> entry.type
                                Document.COLUMN_SIZE -> entry.size
                                else -> null
                            },
                        )
                    }
                }
            }
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val size = checkNotNull(entries.getValue(DocumentsContract.getDocumentId(uri)).size)
            val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val file = File.createTempFile("synthetic", null, cache)
            file.writeBytes(ByteArray(size.toInt()) { it.toByte() })
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
        }

        override fun onCreate() = true

        override fun getType(uri: Uri) = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ) = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }
}
