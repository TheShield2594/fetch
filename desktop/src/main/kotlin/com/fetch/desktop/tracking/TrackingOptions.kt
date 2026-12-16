package com.fetch.desktop.tracking

import com.fetch.tv.core.sync.TvSyncDefaults
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import kotlinx.serialization.Serializable

/** Where the Library opens (the TV's `LibrarySourceMode`, by the same names). */
enum class LibrarySourceOption(val label: String) {
    LOCAL("Fetch (local)"), TRAKT("Trakt"), SIMKL("Simkl"), MDBLIST("MDBList"),
    /** The paired Fetch website's lists. */
    FETCH_WEBSITE("Fetch website")
}

/** Whose resume points fill Continue Watching; shared with the Apple TV. */
typealias WatchProgressSourceOption = com.fetch.tv.data.tracking.WatchProgressSourceOption

/** Where "More like this" comes from (the TV's `MoreLikeThisSourcePreference`). */
enum class MoreLikeThisSourceOption(val label: String) { TRAKT("Trakt"), TMDB("TMDB"), SIMKL("Simkl") }

/** Which id a Simkl anime title opens with; shared with the Apple TV. */
typealias SimklAnimeIdOption = com.fetch.tv.data.tracking.SimklAnimeIdOption

/** Simkl's API; shared with the Apple TV. */
typealias SimklClient = com.fetch.tv.data.tracking.SimklClient

/** A title Simkl recommends next to another; shared with the Apple TV. */
typealias SimklRelated = com.fetch.tv.data.tracking.SimklRelated

/**
 * The TV's Settings › Tracking options (its `trakt_settings`, synced with it): where the Library
 * and Continue Watching come from, how far back Continue Watching goes, where More like this
 * comes from, whether title pages show comments, and the id Simkl anime opens with. Stored by
 * the TV's enum names, so a value this build doesn't know falls back to the default.
 */
@Serializable
data class TrackingOptions(
    val librarySource: String = "TRAKT",
    val watchProgressSource: String = "TRAKT",
    /** Days of Continue Watching to show; 0 shows everything (TV default 60). */
    val continueWatchingDays: Int = TvSyncDefaults.TraktSettings.CONTINUE_WATCHING_DAYS_CAP,
    val moreLikeThisSource: String = "TRAKT",
    val showComments: Boolean = TvSyncDefaults.TraktSettings.SHOW_META_COMMENTS,
    val simklAnimeId: String = "IMDB"
) {
    val library: LibrarySourceOption get() = LibrarySourceOption.entries.firstOrNull { it.name == librarySource } ?: LibrarySourceOption.TRAKT
    val progress: WatchProgressSourceOption get() = WatchProgressSourceOption.entries.firstOrNull { it.name == watchProgressSource } ?: WatchProgressSourceOption.TRAKT
    val moreLikeThis: MoreLikeThisSourceOption get() = MoreLikeThisSourceOption.entries.firstOrNull { it.name == moreLikeThisSource } ?: MoreLikeThisSourceOption.TRAKT
    val animeId: SimklAnimeIdOption get() = SimklAnimeIdOption.entries.firstOrNull { it.name == simklAnimeId } ?: SimklAnimeIdOption.IMDB

    companion object {
        const val DEFAULT_CW_DAYS = 60
        /** The TV's choices for the window; 0 is "All". */
        val CW_DAY_CHOICES = listOf(14, 30, 60, 90, 180, 365, 0)

        /** The TV's bounds: 0 (all), else 7 to 365 days. */
        fun normalizeDays(days: Int): Int = if (days == 0) 0 else days.coerceIn(7, 365)
    }
}

/**
 * Continue Watching's entries within the last [days] days (0: all), as the TV's
 * `continue_watching_days_cap` keeps it. Next Up entries for shows count from their last watch.
 */
fun withinWindow(file: ProgressFile, days: Int, nowMs: Long): ProgressFile {
    if (days <= 0) return file
    val cutoff = nowMs - days * 86_400_000L
    val kept = file.entries.filter { it.lastWatched >= cutoff }
    return if (kept.size == file.entries.size) file else file.copy(entries = kept)
}

/** See [com.fetch.tv.data.tracking.effectiveProgressSource]. */
fun effectiveProgressSource(stored: WatchProgressSourceOption, available: Set<WatchProgressSourceOption>): WatchProgressSourceOption =
    com.fetch.tv.data.tracking.effectiveProgressSource(stored, available)

/** See [com.fetch.tv.data.tracking.playbackForSource]. */
fun playbackForSource(playback: List<ProgressEntry>, source: WatchProgressSourceOption, connected: Set<WatchProgressSourceOption>): List<ProgressEntry> =
    com.fetch.tv.data.tracking.playbackForSource(playback, source, connected)

/** See [com.fetch.tv.data.tracking.simklContentId]. */
fun simklContentId(ids: Map<String, String>, isAnime: Boolean, preference: SimklAnimeIdOption): String? =
    com.fetch.tv.data.tracking.simklContentId(ids, isAnime, preference)

/** The shortest gap between two Trakt/Simkl syncs that window focus starts. */
const val FOCUS_SYNC_MIN_GAP_MS = 2 * 60 * 1000L

/**
 * Whether the window getting focus should sync Trakt and Simkl again: never synced yet, or the
 * last sync is at least [minGapMs] old (focus flickers when dialogs open and close).
 */
fun trackingSyncDueOnFocus(lastSyncAtMs: Long?, nowMs: Long, minGapMs: Long = FOCUS_SYNC_MIN_GAP_MS): Boolean =
    lastSyncAtMs == null || nowMs - lastSyncAtMs >= minGapMs
