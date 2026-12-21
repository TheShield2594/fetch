package com.fetch.tv.kit

import com.fetch.tv.core.poster.CustomPosterUrlResolver
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Stream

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

/**
 * The genres a catalog can be narrowed to ([options], in the addon's order). When the addon
 * requires one ([required]), there is no "All genres": the catalog as Home shows it is
 * [homeGenre], its default.
 */
class CatalogGenres(val options: List<String>, val required: Boolean, val homeGenre: String?)

/**
 * A title on a catalog page, with what its addon's catalog says of it for Home's hero (a
 * [background] and [logo], its [overview], [genres], [runtime] and [imdbRating]) when it does.
 */
class MetaSummary(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val releaseInfo: String?,
    val background: String? = null,
    val logo: String? = null,
    /** The plot ("description" in the addon protocol; that name clashes with NSObject's in Swift). */
    val overview: String? = null,
    val genres: List<String> = emptyList(),
    val runtime: String? = null,
    val imdbRating: String? = null,
    /** The addon's own landscape art, for a landscape card; null when it has none. */
    val landscapePoster: String? = null,
    /** The full release date (yyyy-MM-dd...) when the addon gave one. */
    val released: String? = null,
    /**
     * The addon's poster, when [poster] is the profile's custom poster service's: shown when the
     * custom one doesn't load, as the Android TV falls back to it.
     */
    val posterFallback: String? = null,
)

/**
 * A catalog page: the [titles] the profile may see, and how many the catalog sent ([fetched]),
 * which is where the next page starts. A page can show nothing and still not be the last.
 */
class CatalogPage(val titles: List<MetaSummary>, val fetched: Int)

internal fun Addon.toSummary(manifestUrl: String) = AddonSummary(
    id = id,
    name = displayName,
    logo = logo,
    manifestUrl = manifestUrl,
    catalogs = catalogs.map { it.toSummary(id) }
)

internal fun CatalogDescriptor.toSummary(addonId: String) = CatalogSummary(addonId, apiType, id, name)

/**
 * The title for a screen. [posterPattern]: the profile's custom poster address for that screen
 * ([com.fetch.tv.core.sync.SyncedLayoutSettings.customPosterPatternFor]), which replaces the
 * poster when it resolves for this title (and the landscape art too when it names a `{shape}`),
 * as the Android TV's `withCustomPosterUrl`.
 */
internal fun MetaPreview.toSummary(posterPattern: String? = null): MetaSummary {
    val custom = posterPattern?.let { CustomPosters.of(it, id, imdbId, rawType) }
    return MetaSummary(
        id, rawType, name, custom?.poster ?: poster, releaseInfo,
        background = background?.takeIf { it.isNotBlank() } ?: landscapePoster?.takeIf { it.isNotBlank() },
        logo = logo?.takeIf { it.isNotBlank() },
        overview = description?.takeIf { it.isNotBlank() },
        genres = genres.filter { it.isNotBlank() }.take(3),
        runtime = runtime?.takeIf { it.isNotBlank() },
        imdbRating = imdbRating?.takeIf { it > 0f }?.let { com.fetch.tv.core.util.formatFixed(it.toDouble(), 1) },
        landscapePoster = custom?.landscape ?: landscapePoster?.takeIf { it.isNotBlank() },
        released = released?.takeIf { it.isNotBlank() },
        posterFallback = poster?.takeIf { custom?.poster != null && it.isNotBlank() },
    )
}

/** A title's custom poster and landscape art from the profile's poster service. */
internal class CustomPosters(val poster: String?, val landscape: String?) {
    companion object {
        /** Null when [pattern] gives this title nothing (a placeholder it needs has no value). */
        fun of(pattern: String, id: String, imdbId: String?, type: String): CustomPosters? {
            val ids = CustomPosterUrlResolver.extractIds(id, imdbId)
            val kind = if (type.trim().lowercase() == "movie") "movie" else "series"
            val poster = CustomPosterUrlResolver.resolve(pattern, ids, kind, "poster")
            // Without {shape} the service makes posters only, so landscape art stays the addon's.
            // `%7Bshape%7D` too: the resolver reads URL-encoded placeholders.
            val landscape = if (pattern.replace("%7B", "{", ignoreCase = true).contains("{shape")) CustomPosterUrlResolver.resolve(pattern, ids, kind, "landscape") else null
            return if (poster == null && landscape == null) null else CustomPosters(poster, landscape)
        }
    }
}

/** A row on Home or in search results: a catalog's first page. */
class CatalogRow(
    val catalog: CatalogSummary,
    /**
     * The row's name: the name the profile gave it, else the catalog's (with its addon's in
     * search, "Popular · Cinemeta"), as given; see [typeLabel] and [addonName].
     */
    val title: String,
    val items: List<MetaSummary>,
    /**
     * English for the catalog's type ("Movie", "Series"), shown after the title ("Popular -
     * Movie") with the profile's type suffix on, as the Android TV; null when it shows none.
     * Through `tr` on screen.
     */
    val typeLabel: String? = null,
    /** The addon the row is from, for "from Cinemeta" under the title; null when it shows none. */
    val addonName: String? = null,
) {
    /** This row with [items] in place of its own. */
    fun with(items: List<MetaSummary>): CatalogRow = CatalogRow(catalog, title, items, typeLabel, addonName)
}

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
    val seasons: List<SeasonSummary>,
    /** A movie marked watched (a show's marks are on its episodes). */
    val watched: Boolean = false,
    /** The IMDb id Trakt knows it by; null when it has none (Trakt's buttons then don't show). */
    val imdbId: String? = null,
    /** YouTube ids of the addon's trailers, best first; empty when it gave none. See [FetchKit.trailer]. */
    val trailerIds: List<String> = emptyList(),
    /** Its directors, writers and cast; see [FetchKit.person] for their pages. */
    val cast: List<CastSummary> = emptyList(),
    /** Its age rating ("PG-13", "TV-MA"), as the addon gave it; null when it gave none. */
    val ageRating: String? = null,
    /** Its full release date (yyyy-MM-dd...), when the addon gave one. */
    val released: String? = null,
    /** Its production companies, when known (TMDB's with `tmdb_use_productions`). */
    val studios: List<String> = emptyList(),
    /** A show's networks, when known (TMDB's with `tmdb_use_networks`). */
    val networks: List<String> = emptyList(),
    /** Home's hero: TMDB's title, plot and artwork replace the card's ([FetchKit.homeMeta]). */
    val fromTmdb: Boolean = false,
    /** TMDB's rating ("7.8"), when the profile uses TMDB's basic info; shown apart from IMDb's. */
    val tmdbRating: String? = null
) {
    val isSeries: Boolean get() = seasons.isNotEmpty()
}

/**
 * The movie collection a title belongs to on TMDB ([FetchKit.titleCollection]): its [name] and
 * films in release order; [current] is the open title's place among them, -1 when not listed.
 */
class TitleCollectionSummary(val name: String, val titles: List<MetaSummary>, val current: Int)

/** A trailer to play ([url], an HLS manifest when [isHls]), or [error], why not, worded for the screen. */
class TrailerSummary(val url: String?, val isHls: Boolean, val error: String?)

/**
 * A title page's trailer autoplay ([FetchKit.trailerAutoplay]): [enabled], after [delaySeconds]
 * with the page's first button focused; behind the page when [playInBackground] (paused while
 * it's scrolled down when [pauseOnScroll]), else in place of it until a button is pressed.
 */
class TrailerAutoplaySummary(val enabled: Boolean, val delaySeconds: Int, val playInBackground: Boolean, val pauseOnScroll: Boolean)

/** Home's hero trailer: on, and muted. */
/**
 * Home's focused-card trailer: behind the hero when [enabled], or in the focused landscape card
 * (the Android TV's `EXPANDED_CARD`) when [inCard]; never both.
 */
class HeroTrailerSummary(val enabled: Boolean, val muted: Boolean, val inCard: Boolean = false)

class SeasonSummary(val number: Int, val name: String, val episodes: List<EpisodeSummary>)

/**
 * A title or episode in the profile's play queue (the Android TV's, synced through the website):
 * [subtitle] is "S2 E5 · The Title" for an episode; [season] and [episode] are 0 for a movie.
 */
class QueueSummary internal constructor(
    val videoId: String,
    val contentId: String,
    val contentType: String,
    val name: String,
    val subtitle: String?,
    val poster: String?,
    val backdrop: String?,
    val season: Int,
    val episode: Int,
    internal val item: com.fetch.tv.core.player.EpisodeQueueItem
)

internal fun com.fetch.tv.core.player.EpisodeQueueItem.toSummary() = QueueSummary(
    videoId, contentId, contentType, name, subtitle, poster, backdrop, season ?: 0, episode ?: 0, this
)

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
    val unplayableReason: String?,
    /** What the release name says, most important first: "4K", "DV P8", "HEVC", "DD+ Atmos", "WEB-DL", "18.2 GB", "Cached". */
    val chips: List<String> = emptyList(),
    /** Badge-pack badges with an image, as the Android TV app shows them; see [FetchKit.badgeDisplay]. */
    val badges: List<BadgeSummary> = emptyList(),
    /** "SIZE 4.2 GB" when the addon gave the file's size; shown when [BadgeDisplay.showFileSize]. */
    val sizeBadge: String? = null,
    /** The addon's logo; shown when [BadgeDisplay.showAddonLogo]. */
    val addonLogo: String? = null,
    /** The addon's `behaviorHints.audioDelayMs` for this file (later audio above 0), added to the device's own. */
    val audioDelayMs: Int = 0,
    /** The addon's stream, kept for [FetchKit.rankSources]. */
    internal val stream: Stream? = null,
    /** The id of the installed addon that gave it; null for media servers. Kept with a reused link. */
    internal val addonId: String? = null,
    /** [chips] for a one-line spec: no codec, source, size or "Cached" ([specLabelsFor]). */
    internal val specLabels: List<String> = emptyList()
)

/**
 * The link that last played a movie or episode ("Reuse last link", as on the Android TV), offered
 * before the addons answer. [savedAtMs] is when it played, for "2 hours ago".
 */
class ReusableLinkSummary(val source: StreamSummary, val savedAtMs: Long)

/**
 * What Play best match starts on the sources list: [source], and [note] when it isn't simply the
 * best match ("Same release as last episode": the show's remembered group, with "Reuse binge group").
 */
class PlayPickSummary(val source: StreamSummary, val note: String?)

/**
 * The next episode's source, as the profile's auto-play rules pick it ([FetchKit.nextEpisodePick]):
 * [source] to play now, with [note] saying why when it isn't the best match; or [waiting] for
 * slower addons; or nothing, where [onlySameGroup] says no source came from the last episode's
 * group and the profile doesn't fall back to another.
 */
class NextEpisodePickSummary(
    val source: StreamSummary?,
    val note: String?,
    val waiting: Boolean,
    val onlySameGroup: Boolean,
)

/** A rule from a source's long-press menu: [kind] [PREFER_ADDON] or [NEVER_GROUP], for [value]. */
class SourceRuleSummary(val kind: String, val value: String) {
    companion object {
        const val PREFER_ADDON = "prefer_addon"
        const val NEVER_GROUP = "never_group"
    }
}

/**
 * One thing "Prefer this next time?" offers: [kind] is "group" (a release group), "language"
 * (an audio language's name), "resolution" (its label, "4K", "1080p") or "size" (whole GB), with
 * [value] to show.
 */
class PreferenceSuggestionSummary(val kind: String, val value: String)

/** One source in [RankedSources.sources]. */
class RankedSource(
    val source: StreamSummary,
    /** Why auto-play would skip it (Stream Selection rules, or what this Apple TV can't play); null when it wouldn't. It still plays when picked. */
    val ruledOut: String?
)

/** Every addon's sources so far, best first by the profile's Stream Selection rules, as on the other apps. */
class RankedSources(
    /** The source "Play best match" plays: the best one nothing rules out. */
    val best: StreamSummary?,
    /** Playable sources first, best first; then the ruled-out ones; then the ones Fetch can't open. */
    val sources: List<RankedSource>
)

/** What Play would start for one video, named on the title page before it is pressed. */
class BestMatchPreviewSummary(
    val videoId: String,
    /** Picture, HDR, sound, most important first ("4K", "DV", "Atmos"). */
    val labels: List<String>,
    /** On a debrid service already, so it starts at once. */
    val isCached: Boolean,
    /** False when the addons answered and nothing can play. */
    val hasPick: Boolean,
    /** False while addons are still answering: the pick can still change. */
    val isFinal: Boolean,
    /** How many sources the addons gave, ruled out or not; 0 when not known (a saved pick). */
    val sourceCount: Int = 0,
    /**
     * Set when something other than Best match's ranking picks the file ("Plays your last link",
     * "Same release as last episode"): [labels] is empty and this English note shows instead.
     */
    val decidedBy: String? = null
)

/** How one source answered a sources search: the Android TV's status chip. */
class SourceStatusSummary(
    val name: String,
    /** "timed out", "failed", "torrents only", "no results", "loading"; empty when it gave a source to play. */
    val status: String,
    val isLoading: Boolean,
    /** It gave nothing to play, or hasn't answered yet: the Sources panel names it. */
    val isNoted: Boolean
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
    val fraction: Double,
    /**
     * The show shuffles (its page plays a shuffled episode): Home marks the card, and a Next Up
     * card says Shuffle rather than the next episode, as the Android TV's shuffle badge.
     */
    val shuffle: Boolean = false,
    /**
     * The show shuffles and this Next Up card is Home's own shuffled pick for this visit, as on
     * the Android TV: [videoId] is that episode, which the card plays.
     */
    val shufflePick: Boolean = false,
    /** A Next Up episode that hasn't aired yet ([airDate] says when). */
    val upcoming: Boolean = false,
    /** yyyy-MM-dd: when a Next Up episode airs or aired, when known. */
    val airDate: String? = null,
    /** The episode's still, when known, for a card that shows it. */
    val thumbnail: String? = null,
    /** The show's or movie's logo, for a landscape card. */
    val logo: String? = null,
    /** The addon's poster, when [poster] is the profile's custom poster service's. */
    val posterFallback: String? = null,
)

/**
 * Where to start playing: [seconds] in when above 0, else [percent] of the way through (Trakt's
 * resume points, which have no length) once the stream's length is known. Both 0: the beginning.
 */
class ResumePoint(val seconds: Double, val percent: Double)

/** Why a kids profile can't watch now: [bedtime], else today's allowance is used up. */
class ScreenTimeBlock(val bedtime: Boolean)

/**
 * Someone on a title's page: [character] for the cast, [job] ("Director", "Writer") for the
 * crew; [tmdbId] is 0 when the addon gave only the name.
 */
class CastSummary(val name: String, val character: String?, val photo: String?, val tmdbId: Int, val job: String?)

/**
 * A cast page: the person and their titles, most popular first (`tmdb:` ids). As the Android
 * TV's cast page also shows: [birthday] and [deathday] ("yyyy-MM-dd", null when TMDB has none),
 * their [age] (at death when they have died; -1 when not known), [placeOfBirth], the department
 * they are [knownForDepartment] ("Acting", "Directing"), the rows [knownFor], [movies] and
 * [shows] (released newest first, then announced, then undated; [MetaSummary.releaseInfo] is the
 * year and their role), and [crewFirst] when those rows are their work behind the camera.
 */
class PersonSummary(
    val name: String,
    val photo: String?,
    val biography: String?,
    val credits: List<MetaSummary>,
    val birthday: String? = null,
    val deathday: String? = null,
    val age: Int = -1,
    val placeOfBirth: String? = null,
    val knownForDepartment: String? = null,
    val knownFor: List<MetaSummary> = emptyList(),
    val movies: List<MetaSummary> = emptyList(),
    val shows: List<MetaSummary> = emptyList(),
    val crewFirst: Boolean = false
)

/** A title on a "Because you watched" row, with why: [reasonKind] one of [SuggestionReasons], naming [reasonName]. */
class SuggestedTitle(val meta: MetaSummary, val reasonKind: String, val reasonName: String)

/** The reasons a "Because you watched" title is there (`SuggestionReasons.shared` in Swift). */
object SuggestionReasons {
    const val COLLECTION = "collection"
    const val DIRECTOR = "director"
    const val CREATOR = "creator"
    const val WRITER = "writer"
    const val CAST = "cast"
}

/**
 * A title the card that ends a movie offers: [id] is its addon's (or TMDB's, `tmdb:`, when no
 * addon answered); [reasonKind] and [reasonName] say why TMDB suggests it, as on "Because you
 * watched" (none from Trakt).
 */
class PostPlaySummary(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    /** The plot ("description" clashes with NSObject's in Swift). */
    val overview: String?,
    val releaseInfo: String?,
    val runtime: String?,
    val genres: List<String>,
    val imdbRating: String?,
    val reasonKind: String?,
    val reasonName: String?,
    /** Its IMDb id, for MDBList's ratings when [id] is TMDB's (no addon answered for it); null when unknown. */
    val imdbId: String? = null
)

/** "Because you watched [seedName]": TMDB's titles like one the profile finished. */
class SuggestionRow(val seedId: String, val seedName: String, val items: List<SuggestedTitle>)

/** Ambient Mode for this profile on this Apple TV; [clock] for the clock face, else the artwork slideshow. */
class AmbientSettingsSummary(val enabled: Boolean, val timeoutMinutes: Int, val catalogKeys: List<String>, val clock: Boolean)

/** A catalog the ambient slideshow can draw from: its [title] and the addon it comes from ([source]). */
class AmbientCatalogSummary(val key: String, val title: String, val source: String)

/** Check everything's Sources row: [count] addons installed, [failing] those whose manifest didn't answer. */
class SourcesCheckSummary(val count: Int, val failing: List<String>)

/** A turned-on media server and whether it answered. */
class ServerCheckSummary(val name: String, val ok: Boolean)

/** A tracker the profile is signed in to ([service], e.g. "Trakt") and how its sign-in answered. */
class TrackerCheckSummary(val service: String, val status: String)

/**
 * The clock row: [skewMs] ahead (positive) or behind (negative), 0 when right; [amount] of [unit]
 * ("minutes", "hours" or "days") to say it with.
 */
class ClockCheckSummary(val skewMs: Long, val amount: Int, val unit: String)

/** One row of Check everything as the helper's page shows it. [tone]: "good", "attention" or "checking". */
class HelpReportRowSummary(val key: String, val tone: String, val title: String, val detail: String)

/**
 * A help session: [code] and [helpUrl] only when it was just started; [helperName] once someone
 * typed the code; [changedAt] moves each time they change something. [open] false once it ended.
 */
class HelpSessionSummary(
    val open: Boolean,
    val code: String?,
    val helpUrl: String?,
    val helperName: String?,
    val expiresAt: String?,
    val changedAt: String?,
    val pollIntervalSec: Int,
)

/** The profile's theme ([theme], an AppTheme name) and Custom's colours as "#RRGGBB". */
class ThemeSettingsSummary(val theme: String, val customColors: List<String>)

/**
 * How a theme draws, as "#RRGGBB": the [accent] and the [label] on it, the page [background], the
 * [card] and the focused [focus] fill, and the accent's [gradient] (one colour for most themes).
 * [adjusted] when a Custom colour was lightened to show; Custom saves only when [meetsContrast].
 */
class ThemeLookSummary(
    val accent: String,
    val label: String,
    val background: String,
    val card: String,
    val focus: String,
    val gradient: List<String>,
    val adjusted: Boolean,
    val meetsContrast: Boolean,
)

/**
 * A row Settings search can list: [id] is the app's own, [title] as shown, [englishTitle] so an
 * English word finds it in any language, [place] the page or section it is on.
 */
class SettingsSearchEntry(
    val id: String,
    val title: String,
    val englishTitle: String,
    val place: String,
    val keywords: List<String> = emptyList(),
)
