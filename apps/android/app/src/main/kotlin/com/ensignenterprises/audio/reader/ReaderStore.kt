package com.ensignenterprises.audio.reader

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.OpenableColumns
import com.ensignenterprises.audio.api.models.EbookMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

internal class ReaderStore(
    private val context: Context,
    private val directory: File = context.noBackupFilesDir,
) : ReaderStorage {
    private val lock = Mutex()
    private val appearance = context.getSharedPreferences("reader-appearance", 0)

    override suspend fun books(): List<ReaderBook> =
        withDatabase { database ->
            database
                .query("books", bookColumns, null, null, null, null, "last_opened DESC, id DESC")
                .use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.readBook())
                    }
                }
        }

    suspend fun pick(
        uri: Uri,
        consume: suspend (String, InputStream) -> Unit,
    ) {
        val resolver = context.contentResolver
        withContext(Dispatchers.IO) {
            val name = resolver.displayName(uri)
            resolver.openInputStream(uri)?.use { consume(name, it) } ?: throw IOException()
        }
    }

    override suspend fun import(
        name: String,
        input: InputStream,
    ) {
        withDatabase { database ->
            val text = importText(name, input, ::pdfText)
            database.beginTransaction()
            try {
                if (DatabaseUtils.queryNumEntries(database, "books") >= MAX_READER_BOOKS) {
                    throw ReaderImportException.LibraryFull()
                }
                database.insertOrThrow(
                    "books",
                    null,
                    ContentValues().apply {
                        put("title", readerTitle(name))
                        put("body", text.toByteArray())
                    },
                )
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    override suspend fun document(id: Long): ReaderDocument? =
        withDatabase { database ->
            database
                .query(
                    "books",
                    bookColumns,
                    "id = ?",
                    arrayOf(id.toString()),
                    null,
                    null,
                    null,
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val book = cursor.readBook()
                        val text = database.readBody(id, book.sizeBytes.toInt())
                        ReaderDocument(book.copy(marks = database.readMarks(id)), readerChapters(text))
                    } else {
                        null
                    }
                }
        }

    override suspend fun savePosition(
        id: Long,
        position: ReaderPosition,
        opened: Long,
    ) {
        withDatabase { database ->
            database.update(
                "books",
                ContentValues().apply {
                    put("chapter", position.chapter)
                    put("item", position.item)
                    put("offset", position.toLocalStorage().offset)
                    put("percent", position.percent)
                    put("last_opened", opened)
                },
                "id = ? AND last_opened <= ?",
                arrayOf(id.toString(), opened.toString()),
            )
        }
    }

    override suspend fun saveMarks(
        id: Long,
        marks: List<EbookMark>,
    ) {
        withDatabase { database ->
            database.beginTransaction()
            try {
                database.delete("marks", "book = ?", arrayOf(id.toString()))
                for (mark in marks) {
                    database.insertOrThrow(
                        "marks",
                        null,
                        ContentValues().apply {
                            put("book", id)
                            put("chapter", mark.chapter)
                            put("item", mark.item)
                            put("note", mark.note)
                        },
                    )
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    override suspend fun remove(id: Long) {
        withDatabase { database -> database.delete("books", "id = ?", arrayOf(id.toString())) }
    }

    override suspend fun settings(): ReaderSettings =
        withDatabase { database ->
            database.rawQuery("SELECT font, text_size FROM settings WHERE id = 1", null).use { cursor ->
                if (cursor.moveToFirst()) {
                    ReaderSettings(
                        ReaderFont.valueOf(cursor.getString(0)),
                        appearance.textSize(ReaderTextSize.valueOf(cursor.getString(1))),
                        appearance.getBoolean("dimRead", true),
                        appearance.getBoolean("lineGuide", false),
                        appearance.getInt("brightness", 0).takeIf { it > 0 },
                        ReaderLayout.entries.find { it.name == appearance.getString("layout", null) }
                            ?: ReaderLayout.STANDARD,
                    )
                } else {
                    ReaderSettings()
                }
            }
        }

    override suspend fun saveSettings(settings: ReaderSettings) {
        appearance
            .edit()
            .putBoolean("dimRead", settings.dimRead)
            .putInt("textSize", settings.size)
            .putBoolean("lineGuide", settings.lineGuide)
            .putInt("brightness", settings.brightness ?: 0)
            .putString("layout", settings.layout.name)
            .apply()
        withDatabase { database ->
            database.replaceOrThrow(
                "settings",
                null,
                ContentValues().apply {
                    put("id", 1)
                    put("font", settings.font.name)
                    put("text_size", ReaderTextSize.nearest(settings.size).name)
                },
            )
        }
    }

    private suspend fun <T> withDatabase(operation: (SQLiteDatabase) -> T): T =
        lock.withLock {
            withContext(Dispatchers.IO) {
                try {
                    ReaderDatabase(context, File(directory, "reader.db")).use { operation(it.writableDatabase) }
                } catch (failure: SQLException) {
                    throw IOException("Could not access the reader database", failure)
                }
            }
        }
}

/** An older version of the app changes only the database, and then its choice is the newer one. */
private fun SharedPreferences.textSize(stored: ReaderTextSize): Int =
    getInt("textSize", stored.points).takeIf { ReaderTextSize.nearest(it) == stored } ?: stored.points

private val bookColumns =
    arrayOf("id", "title", "chapter", "item", "offset", "percent", "last_opened", "length(body) AS body_bytes")

private const val BODY_CHUNK_BYTES = 262_144

private fun Cursor.readBook(): ReaderBook =
    ReaderBook(
        id = getLong(getColumnIndexOrThrow("id")),
        title = getString(getColumnIndexOrThrow("title")),
        position =
            ReaderPosition(
                chapter = getInt(getColumnIndexOrThrow("chapter")),
                item = getInt(getColumnIndexOrThrow("item")),
                offset = getInt(getColumnIndexOrThrow("offset")),
                percent = getInt(getColumnIndexOrThrow("percent")),
            ).fromLocalStorage(),
        lastOpened = getLong(getColumnIndexOrThrow("last_opened")),
        sizeBytes = getLong(getColumnIndexOrThrow("body_bytes")),
    )

// CursorWindow cannot hold a multi-megabyte row. Read the UTF-8 blob in bounded pieces.
private fun SQLiteDatabase.readBody(
    id: Long,
    bytes: Int,
): String {
    val body = ByteArray(bytes)
    for (offset in 0 until bytes step BODY_CHUNK_BYTES) {
        rawQuery(
            "SELECT substr(body, ?, ?) FROM books WHERE id = ?",
            arrayOf((offset + 1).toString(), BODY_CHUNK_BYTES.toString(), id.toString()),
        ).use {
            if (!it.moveToFirst()) throw IOException("Book no longer exists")
            it.getBlob(0).copyInto(body, offset)
        }
    }
    return body.decodeToString()
}

private fun ContentResolver.displayName(uri: Uri): String =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "Untitled"

private class ReaderDatabase(
    context: Context,
    file: File,
) : SQLiteOpenHelper(context, file.absolutePath, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE books (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                body BLOB NOT NULL,
                chapter INTEGER NOT NULL DEFAULT 0,
                item INTEGER NOT NULL DEFAULT 0,
                offset INTEGER NOT NULL DEFAULT 0,
                percent INTEGER NOT NULL DEFAULT 0,
                last_opened INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        createMarks(database)
        database.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY, font TEXT NOT NULL, text_size TEXT NOT NULL)")
    }

    override fun onUpgrade(
        database: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        if (oldVersion < 2) createMarks(database)
    }

    private fun createMarks(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE marks (book INTEGER REFERENCES books(id) ON DELETE CASCADE, " +
                "chapter INTEGER, item INTEGER, note TEXT, PRIMARY KEY(book, chapter, item))",
        )
    }
}

private fun SQLiteDatabase.readMarks(id: Long): List<EbookMark> =
    rawQuery("SELECT chapter,item,note FROM marks WHERE book = ?", arrayOf(id.toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(EbookMark(cursor.getInt(0), cursor.getInt(1), cursor.getString(2)))
        }
    }
