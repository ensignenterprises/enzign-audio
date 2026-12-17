package com.ensignenterprises.audio.library

internal enum class StoryGroup(
    val label: String,
    val nameOf: (ShelfEntry) -> String?,
) {
    AUTHORS("Authors", { it.artist }),
    NARRATORS("Narrators", { it.narrator }),
    SERIES("Series", { it.series }),
}

internal fun StoryGroup.shelves(entries: List<ShelfEntry>): Map<String, List<ShelfEntry>> {
    val groups = sortedMapOf<String, MutableList<ShelfEntry>>(String.CASE_INSENSITIVE_ORDER)
    for (entry in entries) {
        val credit = nameOf(entry)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val name =
            if (this == StoryGroup.SERIES && !entry.artist.isNullOrBlank()) "$credit · ${entry.artist}" else credit
        groups.getOrPut(name) { mutableListOf() }.add(entry)
    }
    val order =
        compareBy<ShelfEntry> { it.series.orEmpty().lowercase() }
            .thenBy { it.seriesIndex ?: Double.POSITIVE_INFINITY }
    // Stable ties preserve the server’s chronological story order.
    groups.values.forEach { it.sortWith(order) }
    return groups
}
