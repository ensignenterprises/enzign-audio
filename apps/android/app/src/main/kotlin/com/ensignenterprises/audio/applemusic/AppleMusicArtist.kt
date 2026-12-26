package com.ensignenterprises.audio.applemusic

/** An artist in a playlist or album, with the places of their songs in it. */
internal data class AppleMusicArtist(
    val name: String,
    val positions: List<Int>,
)

/**
 * The artists behind these credits, one credit per song, by name. "Ana & Ben" is an artist of
 * its own, as a duo would be, and its songs also count for Ana when Ana is credited alone on
 * another song.
 */
internal fun List<String>.appleMusicArtists(): List<AppleMusicArtist> {
    val names = linkedMapOf<String, String>()
    map(String::trim).filter(String::isNotEmpty).forEach { names.putIfAbsent(it.lowercase(), it) }
    val positions = names.keys.associateWith { mutableListOf<Int>() }
    forEachIndexed { position, credit ->
        val parts = credit.split(", ", " & ", " feat. ") + credit
        parts.map { it.trim().lowercase() }.distinct().forEach { positions[it]?.add(position) }
    }
    return names
        .map { (key, name) -> AppleMusicArtist(name, positions.getValue(key)) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}
