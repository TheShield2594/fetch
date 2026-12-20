package com.fetch.tv.data.tmdb

import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.TmdbSettings

/**
 * Merges TMDB's details into an addon's [Meta] as the Android TV does: each part only while its
 * switch is on (`tmdb_use_*`), and TMDB's value only where it has one. Trailers and More like
 * this are merged where they're loaded ([SyncedTmdbTrailers], [SyncedTmdbSuggestions]).
 */
object TmdbEnrichment {

    /** A title page's details (`MetaDetailsViewModel.enrichMeta`). */
    fun detail(meta: Meta, title: TmdbTitle?, episodes: Map<Pair<Int, Int>, TmdbEpisode>, settings: TmdbSettings): Meta {
        if (!settings.enabled) return meta
        var m = meta
        if (title != null) {
            m = basics(m, title, settings)
            if (settings.useDetails) {
                m = m.copy(
                    country = title.countries.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: m.country,
                    language = title.language ?: m.language,
                    releaseInfo = m.releaseInfo ?: title.releaseInfo,
                    released = m.released ?: title.releaseDate
                )
            }
            if (settings.useCredits) {
                val people = (title.directors + title.writers + title.cast)
                    .filter { it.name.isNotBlank() }
                    .distinctBy { it.tmdbId?.let { id -> "$id|${it.character}" } ?: (it.name.lowercase() + "|" + it.character.orEmpty()) }
                if (people.isNotEmpty()) m = m.copy(castMembers = people, cast = title.cast.map { it.name }.ifEmpty { m.cast })
                m = m.copy(
                    director = title.directors.map { it.name }.ifEmpty { m.director },
                    writer = title.writers.map { it.name }.ifEmpty { m.writer }
                )
            }
            if (settings.useProductions && title.companies.isNotEmpty()) m = m.copy(productionCompanies = title.companies)
            if (settings.useNetworks && title.networks.isNotEmpty()) m = m.copy(networks = title.networks)
            if (m.imdbId == null && title.imdbId != null) m = m.copy(imdbId = title.imdbId)
        }
        if (settings.useEpisodes && episodes.isNotEmpty()) {
            m = m.copy(videos = m.videos.map { v ->
                val season = v.season
                val number = v.episode
                val ep = if (season != null && number != null) episodes[season to number] else null
                // The addon's release date stays: it decides what has aired, as on the Android TV.
                if (ep == null) v else v.copy(
                    title = ep.title ?: v.title,
                    overview = ep.overview ?: v.overview,
                    thumbnail = ep.still ?: v.thumbnail,
                    runtime = ep.runtimeMinutes ?: v.runtime
                )
            })
        }
        return m
    }

    /**
     * Home's hero with `tmdb_modern_home_enabled` (`updateCatalogItemWithTmdb`): the title,
     * plot and genres, the backdrop and logo, the runtime and status.
     */
    fun home(meta: Meta, title: TmdbTitle?, settings: TmdbSettings): Meta {
        if (!settings.enabled || !settings.modernHomeEnabled || title == null) return meta
        return basics(meta, title, settings)
    }

    /** The parts every screen takes: [TmdbSettings.useBasicInfo], [TmdbSettings.useArtwork] and [TmdbSettings.useDetails]'s runtime and status. */
    private fun basics(meta: Meta, title: TmdbTitle, settings: TmdbSettings): Meta {
        var m = meta
        if (settings.useArtwork) m = m.copy(background = title.backdrop ?: m.background, logo = title.logo ?: m.logo)
        if (settings.useBasicInfo) {
            m = m.copy(name = title.title ?: m.name, description = title.overview ?: m.description, genres = title.genres.ifEmpty { m.genres })
        }
        if (settings.useDetails) {
            m = m.copy(runtime = title.runtimeMinutes?.let { "$it min" } ?: m.runtime, status = title.status ?: m.status)
        }
        return m
    }

    /**
     * A Continue Watching card's art and text with `tmdb_enrich_continue_watching`
     * (`HomeViewModelContinueWatching`): null fields keep the card's own.
     */
    fun continueWatching(title: TmdbTitle?, episode: TmdbEpisode?, settings: TmdbSettings): CardArt? {
        if (!settings.enabled || !settings.enrichContinueWatching) return null
        return CardArt(
            name = title?.title.takeIf { settings.useBasicInfo },
            poster = title?.poster.takeIf { settings.useArtwork },
            backdrop = title?.backdrop.takeIf { settings.useArtwork },
            logo = title?.logo.takeIf { settings.useArtwork },
            episodeTitle = episode?.title.takeIf { settings.useEpisodes },
            thumbnail = episode?.still.takeIf { settings.useEpisodes }
        )
    }

    /** What TMDB changes on a Continue Watching card; null keeps the card's own. */
    data class CardArt(
        val name: String? = null,
        val poster: String? = null,
        val backdrop: String? = null,
        val logo: String? = null,
        val episodeTitle: String? = null,
        val thumbnail: String? = null
    )
}
