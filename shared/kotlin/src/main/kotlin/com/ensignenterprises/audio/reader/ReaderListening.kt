package com.ensignenterprises.audio.reader

internal val recommendedVoices = listOf("Kokoro · Heart (US)", "Kokoro · Michael (US)")

internal fun preferredNarrator(
    available: List<String>,
    saved: String?,
): String? =
    saved?.takeIf { it in available }
        ?: recommendedVoices.firstOrNull { it in available }
        ?: available.firstOrNull { it.startsWith("en", ignoreCase = true) }
        ?: available.firstOrNull()

@Suppress("MagicNumber")
internal fun recentReading(books: List<ReaderBook>): List<ReaderBook> =
    books
        .filter { it.lastOpened > 0L && it.position.percent < 100 }
        .sortedByDescending(ReaderBook::lastOpened)
        .take(6)
