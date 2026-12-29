@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipInputStream

internal const val MAX_SOURCE = 32 * 1024 * 1024

internal fun InputStream.boundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
        if (count < 0) return output.toByteArray()
        if (count > limit - output.size()) throw ReaderImportException.TooLarge()
        output.write(buffer, 0, count)
    }
}

internal fun importText(
    name: String,
    input: InputStream,
    pdf: (ByteArray) -> String,
): String {
    val extension = name.substringAfterLast('.').lowercase()
    if (extension !in setOf("epub", "pdf")) return readBookText(input)
    val source = input.boundedBytes(MAX_SOURCE)
    val text =
        try {
            if (extension == "pdf") pdf(source) else epubText(source)
        } catch (failure: IOException) {
            // All of it was read already, so the file is damaged.
            throw failure as? ReaderImportException ?: ReaderImportException.InvalidText()
        } catch (_: RuntimeException) {
            throw ReaderImportException.InvalidText()
        }
    return readBookText(text.byteInputStream())
}

// Entries stay in memory. Never extract paths, run markup, or fetch external resources.
private fun epubText(source: ByteArray): String {
    val files = mutableMapOf<String, ByteArray>()
    var remaining = MAX_SOURCE
    ZipInputStream(source.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            require(files.size < 4096 && entry.name !in files)
            val data = zip.boundedBytes(remaining)
            remaining -= data.size
            if (entry.name.substringAfterLast('.').lowercase() in setOf("xml", "opf", "html", "htm", "xhtml")) {
                files[entry.name] = data
            }
        }
    }

    fun xml(path: String) = Jsoup.parse(files.getValue(path).decodeToString(), "", Parser.xmlParser())
    val path = xml("META-INF/container.xml").selectFirst("rootfile")!!.attr("full-path")
    val book = xml(path)
    val base = URI(null, null, "/$path", null)
    val manifest =
        book.select("manifest > item").associate {
            it.id() to base.resolve(it.attr("href").replace(" ", "%20")).path.removePrefix("/")
        }
    val spaces = Regex("""\s+""")
    val seen = mutableSetOf<String>()
    return buildString {
        for (ref in book.select("spine > itemref")) {
            val file = manifest.getValue(ref.attr("idref"))
            if (!seen.add(file)) continue
            val body =
                Jsoup
                    .parse(
                        files
                            .getValue(file)
                            .decodeToString()
                            .replace('\n', ' ')
                            .replace('\r', ' '),
                    ).body()
            body.select("script,style,iframe,object,svg,nav").remove()
            body.select("p,div,br,li,h1,h2,h3,h4,h5,h6,section,tr").before("\n").after("\n")
            val text =
                body
                    .wholeText()
                    .lineSequence()
                    .map { it.trim().replace(spaces, " ") }
                    .filter(String::isNotEmpty)
                    .joinToString("\n")
            if (text.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(text)
            }
            if (length > MAX_BOOK_BYTES) throw ReaderImportException.TooLarge()
        }
    }
}
