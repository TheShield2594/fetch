package com.fetch.tv.kit

import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.MetaPreview

/** An installed addon as the Apple TV app shows it. */
class AddonSummary(
    val id: String,
    val name: String,
    val logo: String?,
    /** The address it was installed from; the app stores these to reinstall at launch. */
    val manifestUrl: String,
    val catalogs: List<CatalogSummary>
)

/** One of an addon's catalogs; pass it back to [FetchKit.catalog] to load a page. */
class CatalogSummary(
    val addonId: String,
    /** The addon's own type string ("movie", "series", "tv", …). */
    val type: String,
    val id: String,
    val name: String
)

/** A title on a catalog page. */
class MetaSummary(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val releaseInfo: String?
)

internal fun Addon.toSummary(manifestUrl: String) = AddonSummary(
    id = id,
    name = displayName,
    logo = logo,
    manifestUrl = manifestUrl,
    catalogs = catalogs.map { it.toSummary(id) }
)

internal fun CatalogDescriptor.toSummary(addonId: String) = CatalogSummary(addonId, apiType, id, name)

internal fun MetaPreview.toSummary() = MetaSummary(id, rawType, name, poster, releaseInfo)

/** A row on Home or in search results: a catalog's first page. */
class CatalogRow(
    val catalog: CatalogSummary,
    /** The catalog's name with its addon's, e.g. "Popular · Cinemeta". */
    val title: String,
    val items: List<MetaSummary>
)

/** A movie or show's detail page. */
class MetaDetail(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?,
    /** The plot ("description" in the addon protocol; that name clashes with NSObject's in Swift). */
    val overview: String?,
    val releaseInfo: String?,
    val runtime: String?,
    val genres: List<String>,
    val imdbRating: String?,
    /** Seasons in order, specials (season 0) last; empty for a movie. */
    val seasons: List<SeasonSummary>
) {
    val isSeries: Boolean get() = seasons.isNotEmpty()
}

class SeasonSummary(val number: Int, val name: String, val episodes: List<EpisodeSummary>)

class EpisodeSummary(
    /** The video id to ask for streams with. */
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val overview: String?,
    val thumbnail: String?,
    /** yyyy-MM-dd when known. */
    val released: String?,
    val watched: Boolean
)

/** One addon's answer to a sources request. */
class AddonStreams(
    val addonName: String,
    val streams: List<StreamSummary>,
    /** Why it gave none ("Timed out", "HTTP 503"), or null. */
    val error: String?
)

/** A source to play. */
class StreamSummary(
    val addonName: String,
    /** The addon's label, often the quality ("1080p", "4K HDR"). */
    val name: String,
    /** The rest of the addon's text: file name, size, seeders and so on. */
    val detail: String,
    /** A direct link the player can open; null for torrents and external links. */
    val url: String?,
    /** Why [url] is null, to show on the row. */
    val unplayableReason: String?
)

/** A Continue Watching card. */
class ProgressSummary(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val background: String?,
    /** The video to play: the episode in progress, or the next one for Next Up. */
    val videoId: String,
    val season: Int,
    val episode: Int,
    val episodeTitle: String?,
    val upNext: Boolean,
    /** "38m left", "Next Up", "S2 E5 · 12m left" and so on. */
    val label: String,
    /** 0–1, how far through; 0 for Next Up. */
    val fraction: Double
)
