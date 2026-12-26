@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

/** The word tables of tools/kokoro-english.tsv, which the Swift narrator reads too. */
internal class EnglishTables(
    lines: Sequence<String>,
) {
    private val lists = mutableMapOf<String, MutableSet<String>>()
    private val rows = mutableMapOf<String, LinkedHashMap<String, List<String>>>()

    init {
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val columns = line.split('\t')
            if (columns.size == 2) {
                lists.getOrPut(columns[0], ::mutableSetOf) += columns[1].split(' ')
            } else {
                rows.getOrPut(columns[0], ::LinkedHashMap)[columns[1]] = columns.drop(2)
            }
        }
    }

    fun has(
        table: String,
        word: String?,
    ): Boolean = word != null && lists[table]?.contains(word) == true

    fun row(
        table: String,
        word: String,
    ): List<String>? = rows[table]?.get(word)

    fun value(
        table: String,
        word: String,
    ): String? = row(table, word)?.first()

    fun entries(table: String): Map<String, List<String>> = rows[table].orEmpty()
}

/**
 * A dictionary searched in the sorted file it comes from.
 * As a map, a quarter of a million words would take a phone tens of megabytes.
 */
internal class SoundTable(
    private val bytes: ByteArray,
) {
    constructor(words: Map<String, String>) : this(
        words
            .toSortedMap()
            .entries
            .joinToString("") { "${it.key}\t${it.value}\n" }
            .encodeToByteArray(),
    )

    operator fun get(word: String): String? {
        val key = word.encodeToByteArray()
        var low = 0
        var high = bytes.size
        while (low < high) {
            val start = lineStart((low + high) / 2, low)
            val end = lineEnd(start)
            val order = compare(key, start)
            when {
                order == 0 -> return bytes.decodeToString(start + key.size + 1, end)
                order < 0 -> high = start
                else -> low = end + 1
            }
        }
        return null
    }

    private fun lineStart(
        from: Int,
        floor: Int,
    ): Int {
        var at = from
        while (at > floor && bytes[at - 1] != NEWLINE) at--
        return at
    }

    private fun lineEnd(from: Int): Int {
        var at = from
        while (at < bytes.size && bytes[at] != NEWLINE) at++
        return at
    }

    private fun compare(
        key: ByteArray,
        start: Int,
    ): Int {
        for (index in 0..key.size) {
            val wanted = if (index < key.size) key[index].toInt() and 0xFF else -1
            val byte = bytes[start + index]
            val found = if (byte == TAB) -1 else byte.toInt() and 0xFF
            if (wanted != found) return wanted - found
            if (wanted < 0) break
        }
        return 0
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        const val TAB = '\t'.code.toByte()
    }
}
