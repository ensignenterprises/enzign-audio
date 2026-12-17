package com.ensignenterprises.audio.playlists

/** Item IDs with the item at [from] moved to [to], for a reorder request. */
internal fun List<String>.moved(
    from: Int,
    to: Int,
): List<String> {
    if (from !in indices || to !in indices || from == to) return this
    val result = toMutableList()
    result.add(to, result.removeAt(from))
    return result
}
