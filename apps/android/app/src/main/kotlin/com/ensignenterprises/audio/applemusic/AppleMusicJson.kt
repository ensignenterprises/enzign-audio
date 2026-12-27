package com.ensignenterprises.audio.applemusic

// The slices of the Apple Music API's library resources this app reads. Every field is
// optional, so a field Apple drops leaves a gap instead of failing the page.

internal class PageJson(
    val data: List<ResourceJson?>?,
    val next: String?,
    val results: SearchResultsJson? = null,
)

internal class SearchResultsJson(
    val songs: PageJson?,
)

internal class ResourceJson(
    val id: String?,
    val type: String?,
    val attributes: AttributesJson?,
    val relationships: RelationshipsJson?,
)

internal class AttributesJson(
    val name: String?,
    val artistName: String?,
    val albumName: String?,
    val artwork: ArtworkJson?,
    val playParams: PlayParamsJson?,
)

internal class ArtworkJson(
    val url: String?,
)

internal class PlayParamsJson(
    val catalogId: String?,
    val globalId: String?,
)

internal class RelationshipsJson(
    val catalog: CatalogJson?,
)

internal class CatalogJson(
    val data: List<CatalogRefJson>?,
)

internal class CatalogRefJson(
    val id: String?,
)
