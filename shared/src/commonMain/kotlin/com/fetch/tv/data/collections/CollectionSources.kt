package com.fetch.tv.data.collections

import com.fetch.tv.data.tracking.TraktListPage
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonCatalogCollectionSource
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CollectionSource
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.FetchListCollectionSource
import com.fetch.tv.domain.model.LocalListCollectionSource
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbCollectionMediaType
import com.fetch.tv.domain.model.TmdbCollectionSource
import com.fetch.tv.domain.model.TmdbCollectionSourceType
import com.fetch.tv.domain.model.TraktCollectionSource
import com.fetch.tv.domain.model.findCollectionCatalog

/** What the desktop and Apple TV share about collection folder sources, as the TV reads them. */
object CollectionSources {
    /** Trakt list items read a page at a time. */
    const val TRAKT_PAGE_LIMIT = 50

    /** A Trakt list page's movies ([series] false) or shows, as titles, each once. */
    fun traktPreviews(page: TraktListPage, series: Boolean): List<MetaPreview> {
        return page.items.filter { it.isShow == series }.map { item ->
            MetaPreview(
                id = item.id,
                type = if (series) ContentType.SERIES else ContentType.MOVIE,
                rawType = if (series) "series" else "movie",
                name = item.title,
                poster = item.poster,
                posterShape = PosterShape.POSTER,
                background = item.fanart,
                logo = item.logo,
                description = item.overview,
                releaseInfo = item.year?.toString(),
                imdbRating = item.rating?.toFloat(),
                genres = item.genres,
                runtime = item.runtime?.let { "$it min" },
                imdbId = item.id.takeIf { it.startsWith("tt") }
            )
        }.distinctBy { "${it.apiType}:${it.id}" }
    }

    /** The catalog request's `genre` extra, when the source names one. */
    fun genreExtra(source: AddonCatalogCollectionSource): Map<String, String> =
        source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) }?.let { mapOf("genre" to it) }.orEmpty()

    /** The source's addon and catalog: its own addon first, then any that has the catalog (as on TV). */
    fun findCatalog(addons: List<Addon>, source: AddonCatalogCollectionSource): Pair<Addon, CatalogDescriptor>? {
        val own = addons.firstOrNull { it.id == source.addonId }
        if (own != null) {
            val catalog = own.catalogs.findCollectionCatalog(source.type, source.catalogId)
                ?: own.catalogs.findCollectionCatalog(source.type, source.catalogId.substringBefore(","))
            if (catalog != null) return own to catalog
        }
        for (addon in addons) {
            addon.catalogs.findCollectionCatalog(source.type, source.catalogId)?.let { return addon to it }
        }
        return null
    }

    private fun typeName(type: String): String = when (type.lowercase()) {
        "movie" -> "Movies"
        "series" -> "Series"
        else -> type.replaceFirstChar { it.uppercase() }
    }

    /** A source's tab name and its kind, as the TV labels folder tabs. */
    fun label(source: CollectionSource, addons: List<Addon>): Pair<String, String> = when (source) {
        is AddonCatalogCollectionSource -> {
            val catalog = findCatalog(addons, source)?.second
            val typeLabel = typeName(source.type)
            val base = catalog?.name?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() } ?: typeLabel
            val genre = source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) }
            (if (genre != null) "$base · $genre" else base) to typeLabel
        }
        is TmdbCollectionSource -> source.title to when (source.sourceType) {
            TmdbCollectionSourceType.LIST -> "TMDB List"
            TmdbCollectionSourceType.COLLECTION -> "Movie collection"
            TmdbCollectionSourceType.COMPANY -> "Production company"
            TmdbCollectionSourceType.NETWORK -> "Network"
            TmdbCollectionSourceType.PERSON -> "Person credits"
            TmdbCollectionSourceType.DIRECTOR -> "Director credits"
            TmdbCollectionSourceType.DISCOVER -> "TMDB Discover"
        }
        is TraktCollectionSource -> source.title to if (source.mediaType == TmdbCollectionMediaType.TV) "Trakt series list" else "Trakt movie list"
        is FetchListCollectionSource -> source.title to "Website list"
        is LocalListCollectionSource -> source.title to "Local list"
    }

    /**
     * The TV's "All" tab: each source's titles in turn, first come first kept. A title is its type
     * and id, so a movie and a series that share an id (`tmdb:42`) both stay.
     */
    fun roundRobin(lists: List<List<MetaPreview>>): List<MetaPreview> {
        val result = mutableListOf<MetaPreview>()
        val seen = mutableSetOf<String>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (list in lists) {
            val item = list.getOrNull(i) ?: continue
            if (seen.add("${item.apiType}:${item.id}")) result += item
        }
        return result
    }
}
