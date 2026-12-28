package com.fetch.desktop

import com.fetch.tv.domain.filterrows.FilterRowsFile
import com.fetch.tv.domain.filterrows.FilterRowSource
import com.fetch.tv.domain.filterrows.FilterRow
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.website.api.FetchWebsiteProgress
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.WebsiteProfileLockedException
import kotlinx.datetime.toKotlinLocalDate
import androidx.compose.foundation.lazy.LazyListState
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.search.SearchSource
import com.fetch.desktop.search.SearchState
import com.fetch.tv.domain.search.LibraryIds
import com.fetch.tv.domain.search.libraryIdSet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.create
import com.fetch.desktop.data.AddonStore
import com.fetch.desktop.data.DesktopBackup
import com.fetch.desktop.data.RestoreReport
import com.fetch.tv.data.backup.BackupProfile
import com.fetch.tv.data.backup.TvBackupFormat
import com.fetch.desktop.data.DesktopProfile
import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.addonsDir
import com.fetch.desktop.data.profileDir
import com.fetch.desktop.data.JsonFile
import com.fetch.desktop.data.LibraryEntry
import com.fetch.desktop.data.LibraryFile
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.desktop.data.ProfileWriteGate
import com.fetch.tv.data.history.NextUpHiding
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.history.episodeTag
import com.fetch.desktop.data.libraryFile
import com.fetch.desktop.data.progressFile
import com.fetch.desktop.data.settingsFile
import com.fetch.desktop.data.toPreview
import com.fetch.desktop.player.ExternalPlayer
import com.fetch.desktop.data.SubtitleMode
import com.fetch.desktop.data.AutoPlayMode
import com.fetch.desktop.tmdb.TmdbClient
import com.fetch.desktop.tmdb.TmdbEntityKind
import com.fetch.desktop.tmdb.TmdbState
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.MetaCompany
import com.fetch.desktop.data.VideoFit
import com.fetch.tv.core.streams.ranking.StreamTitleParser
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.desktop.player.MpvArgs
import com.fetch.desktop.player.MpvProgress
import com.fetch.desktop.badges.StreamBadgesState
import com.fetch.desktop.data.AppDirs
import com.fetch.desktop.ratings.CertificationCache
import com.fetch.desktop.ratings.RatingsResolver
import com.fetch.desktop.ratings.TmdbCertificationClient
import com.fetch.desktop.ratings.TmdbCredentials
import com.fetch.desktop.parental.PinGate
import com.fetch.desktop.sync.applyTo
import com.fetch.desktop.sync.changedFrom
import com.fetch.desktop.sync.toRemoteSharedSettings
import com.fetch.desktop.sync.SyncMerge
import com.fetch.tv.data.mediaserver.client.ServerStream
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.desktop.servers.ServersStore
import com.fetch.desktop.skip.IntroDbClient
import com.fetch.desktop.skip.Segment
import com.fetch.desktop.ui.extras
import com.fetch.desktop.skip.SegmentType
import com.fetch.desktop.player.embedded.EmbeddedMpv
import com.fetch.desktop.player.embedded.LibMpv
import com.fetch.desktop.skip.SkipPlanner
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import com.fetch.desktop.playback.DesktopAutoPlaySelection
import com.fetch.desktop.playback.NextEpisodeRules
import com.fetch.desktop.playback.toShared
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.desktop.tracking.TrackingStore
import com.fetch.tv.core.addon.AddonUrls
import com.fetch.tv.core.addon.needsConfiguration
import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.core.streams.ranking.StreamRanker
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.supportsExtra
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import com.fetch.desktop.data.ProfileLimits
import com.fetch.desktop.parental.Parental
import com.fetch.desktop.parental.ScreenTimeBlock
import com.fetch.desktop.parental.ScreenTimeDay
import com.fetch.desktop.parental.screenTimeFile
import com.fetch.tv.domain.settings.SettingsPageId
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/**
 * The desktop's Settings pages: one per page of the shared catalogue the desktop has, in its rail
 * order (#899). Names, groups and which page opens which come from the catalogue ([id]), so they
 * match the TV app's; `tr` shows them in the UI language.
 */
enum class SettingsPage(val id: SettingsPageId) {
    PROFILES(SettingsPageId.PROFILES),
    /** Essential mode's single Playback page (see [com.fetch.desktop.data.ExperiencePolicy]). */
    PLAYBACK_BASICS(SettingsPageId.PLAYBACK_BASICS),
    PLAYER(SettingsPageId.PLAYER),
    STREAM_SELECTION(SettingsPageId.STREAMS),
    STREAM_BADGES(SettingsPageId.STREAM_BADGES),
    UP_NEXT(SettingsPageId.UP_NEXT),
    AUDIO(SettingsPageId.AUDIO),
    SUBTITLES(SettingsPageId.SUBTITLES),
    VIDEO(SettingsPageId.VIDEO),
    SKIP_SEGMENTS(SettingsPageId.SKIP_SEGMENTS),
    ADDONS(SettingsPageId.ADDONS),
    MEDIA_SERVERS(SettingsPageId.MEDIA_SERVERS),
    LIVE_TV(SettingsPageId.LIVE_TV),
    /** Sources › Metadata: TMDB and MDBList, each a page of its own. */
    METADATA(SettingsPageId.METADATA),
    TMDB(SettingsPageId.TMDB),
    MDBLIST(SettingsPageId.MDBLIST),
    /** Home › Home: Home catalogs, Filter rows and Home folders, each a page of its own. */
    HOME(SettingsPageId.HOME),
    HOME_CATALOGS(SettingsPageId.HOME_CATALOGS),
    FILTER_ROWS(SettingsPageId.FILTER_ROWS),
    COLLECTIONS(SettingsPageId.HOME_FOLDERS),
    LAYOUT(SettingsPageId.LAYOUT),
    APPEARANCE(SettingsPageId.APPEARANCE),
    ACCOUNT(SettingsPageId.ACCOUNT),
    TRACKING(SettingsPageId.TRACKING),
    /** Tracking › Import from another source. */
    IMPORT(SettingsPageId.IMPORT),
    YOUTUBE(SettingsPageId.YOUTUBE),
    CHECK_EVERYTHING(SettingsPageId.CHECK_EVERYTHING),
    /** System › Advanced: the Essential / Advanced switch, as on TV. */
    ADVANCED(SettingsPageId.ADVANCED),
    ABOUT(SettingsPageId.ABOUT);

    /** The page's name, in English, as both apps call it. */
    val label: String get() = id.englishName

    /** The rail heading it is under, in English. */
    val group: String get() = id.group.englishName

    /** The page a row (or a hub's list) opens this one from, or null for a rail page. */
    val parent: SettingsPage? get() = id.parent?.let(::of)

    /** The rail entry this page belongs under. */
    val railPage: SettingsPage get() = parent ?: this

    companion object {
        /** The desktop's page for a catalogue page; the catalogue's pages for desktop all have one. */
        fun of(id: SettingsPageId): SettingsPage = entries.first { it.id == id }
    }
}

sealed interface Screen {
    data object Home : Screen
    data object Search : Screen
    data object Discover : Screen
    /** The channels of live-TV addons and media servers, with a guide. */
    data object LiveTv : Screen
    data object Library : Screen
    /** Upcoming and recent episodes of the shows this profile follows (from the Library). */
    data object Calendar : Screen
    /** Watch statistics and the year in review (from the Library). */
    data object Stats : Screen
    data class Settings(val page: SettingsPage = SettingsPage.PLAYER) : Screen
    /**
     * [autoPlay] starts the best match as soon as the sources are in (Play on the home hero or a
     * Continue Watching card). [videoId] picks the episode, for Continue Watching.
     */
    data class Detail(val preview: MetaPreview, val autoPlay: Boolean = false, val videoId: String? = null) : Screen
    /** A cast or crew member's TMDB page. */
    data class Person(val tmdbId: Int, val name: String) : Screen
    /** A Home row's whole catalog, a page at a time (TV: See all). */
    data class SeeAll(val rowKey: String, val title: String) : Screen
    /** A studio's or network's titles, from TMDB. */
    data class Entity(val kind: TmdbEntityKind, val tmdbId: Int, val name: String) : Screen
    /** The YouTube page (sidebar, while signed in): its feeds and search. */
    data object YouTube : Screen
    /** A YouTube channel, playlist or "View all" page opened from it. */
    data class YouTubeBrowse(val target: com.fetch.tv.data.youtube.YouTubeBrowseTarget) : Screen
    /** A collection folder's page (see [com.fetch.desktop.collections.CollectionsState]). */
    data class Folder(val collectionId: String, val folderId: String) : Screen
}

/** A home row: one addon catalog and what it returned. */
data class CatalogRow(
    val addon: Addon,
    val catalog: CatalogDescriptor,
    val items: List<MetaPreview> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    /** Set for a filter row over this catalog: its own key and title, and its genre. */
    val filter: FilterRow? = null
) {
    val key: String get() = filter?.let(::filterRowKey) ?: "${addon.baseUrl}|${catalog.apiType}|${catalog.id}"

    /** The row's keys for Catalog order: its own, and the TV's (`addonId_type_catalogId`). */
    val ordered: com.fetch.desktop.addons.OrderedCatalog
        get() = com.fetch.desktop.addons.OrderedCatalog(key, if (filter != null) key else com.fetch.desktop.addons.tvCatalogKey(addon.id, catalog.apiType, catalog.id))

    /** The genre a filter row asks the catalog for. */
    val extra: Map<String, String> get() = filter?.filters?.genre?.let { mapOf("genre" to it) }.orEmpty()

    /** The row's heading, as the TV app writes it: "Popular films", "Popular shows", or just "Popular". */
    fun title(showType: Boolean): String {
        val name = (filter?.title ?: catalog.name).replaceFirstChar { it.uppercase() }
        if (!showType) return name
        return when (catalog.apiType.lowercase()) {
            "movie" -> tr("%1\$s films", name)
            "series" -> tr("%1\$s shows", name)
            else -> "$name ${typeLabel(catalog.apiType).lowercase()}"
        }
    }

    val title: String get() = title(showType = true)
}

fun typeLabel(type: String): String = when (type.lowercase()) {
    "movie" -> "Movies"
    "series" -> "Series"
    "channel" -> "Channels"
    "tv" -> "TV"
    else -> type.replaceFirstChar { it.uppercase() }
}

/** The sources for one title or episode, ranked by the TV app's StreamRanker. */
data class SourcesState(
    val preview: MetaPreview,
    val video: Video?,
    val videoId: String,
    val label: String,
    /** "S2 E6" for an episode, null for a movie. */
    val episodeTag: String? = null,
    val loading: Boolean = true,
    /** Every stream the addons sent, kept so a change to the rules can rank them again. */
    val streams: List<Stream> = emptyList(),
    val ranked: List<RankedStream> = emptyList(),
    val failedAddons: List<String> = emptyList(),
    /** Each addon's answer so far, for the fetching panel (sources arrive as each addon answers). */
    val addons: List<com.fetch.desktop.playback.AddonProgress> = emptyList(),
    /** Not asked yet: "Show the pick on the Play button" is off, so Play asks the addons. */
    val idle: Boolean = false
) {
    /** What auto-play would pick: the best source the rules didn't rule out. */
    val best: RankedStream? get() = ranked.firstOrNull { it.isEligible }
}

/**
 * The desktop app's state. Network work runs on [Dispatchers.IO]; state is only written from
 * [scope], which is the window's composition scope.
 */
class AppState(
    private val scope: CoroutineScope,
    val profiles: ProfilesState = ProfilesState(),
    /** The profile this state belongs to; switching profiles makes a new [AppState]. */
    val profile: DesktopProfile = profiles.active ?: profiles.profiles.first(),
    /** The Fetch website sign-in, shared by every profile; null in tests. */
    val website: com.fetch.desktop.website.FetchWebsiteState? = null,
    private val client: AddonClient = AddonClient.create().apply { health = com.fetch.desktop.addons.AddonHealthTracker.shared },
    private val store: AddonStore = AddonStore(File(addonsDir(profile), "addons.json")),
    private val settingsStore: JsonFile<DesktopSettings> = settingsFile(profileDir(profile)),
    private val libraryStore: JsonFile<LibraryFile> = libraryFile(profileDir(profile)),
    private val progressStore: JsonFile<ProgressFile> = progressFile(profileDir(profile))
) {
    var screen: Screen by mutableStateOf(Screen.Home)
        private set
    /** Where the keyboard and the scrolling are on [screen]; each step back keeps its own (#1752). */
    var place: com.fetch.desktop.ui.PagePlace by mutableStateOf(com.fetch.desktop.ui.PagePlace())
        private set
    private val backStack = ArrayDeque<Pair<Screen, com.fetch.desktop.ui.PagePlace>>()

    /** The open page's place and those of the pages Back leads to. */
    val placeIds: Set<Int> get() = backStack.mapTo(mutableSetOf(place.id)) { it.second.id }

    var settings: DesktopSettings by mutableStateOf(settingsStore.load().migrated())
        private set

    val addons = mutableStateListOf<Addon>()
    var addonsLoading by mutableStateOf(true)
        private set
    /** Saved addon URLs that didn't answer at startup, with why. They stay saved. */
    val unreachableAddons = mutableStateListOf<Pair<String, String>>()

    /** Every home-able catalog, in addon order; [homeRows] applies the pins and hidden ones. */
    val rows = mutableStateListOf<CatalogRow>()
    /** Home's scroll position, kept here so coming back from a title lands where you left. */
    val homeListState = LazyListState()

    val library = mutableStateListOf<LibraryEntry>().apply { addAll(libraryStore.load().items) }
    var progress: ProgressFile by mutableStateOf(progressStore.load())
        private set
    /**
     * The newest progress not yet on disk ([storeProgress]), plus a gate that stops writes into
     * this profile's folder once the Fetch website says the profile is gone (#1535).
     */
    private val profileWrites = ProfileWriteGate<ProgressFile>()

    var detailMeta: Meta? by mutableStateOf(null)
        private set
    var detailLoading by mutableStateOf(false)
        private set
    var sources: SourcesState? by mutableStateOf(null)
        private set
    private var sourcesJob: Job? = null
    private var autoPlayPending = false

    /** The sources list sliding in over the detail page. */
    var sourcesPanelOpen by mutableStateOf(false)

    /** Queue, "Prefer this next time", content warnings, the movie's recommendation; see [PlaybackExtras]. */
    val extras = PlaybackExtras(scope, object : PlaybackExtras.Host {
        override val settings: DesktopSettings get() = this@AppState.settings
        override fun updateSettings(change: (DesktopSettings) -> DesktopSettings) = this@AppState.updateSettings(change)
        override fun message(text: String) { message = text }
        override val tmdb: TmdbClient? get() = this@AppState.tmdb.client.takeIf { this@AppState.tmdb.active && settings.tmdb.useMoreLikeThis }
        override val tmdbLanguage: String get() = settings.tmdb.language
        override fun allowed(preview: MetaPreview): Boolean = this@AppState.allowed(preview)
        override fun isWatched(id: String): Boolean = this@AppState.isWatched(id)
        override fun rating(target: PlaybackTarget): String? {
            val meta = detailMeta?.takeIf { it.id == target.contentId }
            return ratingOf(meta?.imdbId ?: target.contentId, target.contentType, meta?.ageRating, meta?.country).first
        }
    })

    val discover = DiscoverState(scope, client) { key -> updateSettings { it.copy(discoverCatalog = key) } }

    /** Whether this profile may have Live TV: channels carry no ratings, so not with limits. */
    val liveTvAllowed: Boolean get() = !limits.isRestricted && kidsRules == null

    private val guideHttp by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /** Live TV: its channels, guide, reminders and Home's Live now row. */
    val liveTv by lazy {
        com.fetch.desktop.livetv.LiveTvState(
            scope,
            com.fetch.desktop.livetv.LiveTvRepository(
                scope, client, servers,
                addons = { activeAddons },
                xmltvUrls = { settings.layout.liveTv.xmltvUrls.orEmpty() },
                openGuide = { url ->
                    val response = guideHttp.newCall(okhttp3.Request.Builder().url(url).build()).execute()
                    if (!response.isSuccessful) response.use { error("HTTP ${it.code}") }
                    requireNotNull(response.body) { "Empty guide" }.byteStream()
                }
            ),
            com.fetch.desktop.livetv.liveTvDeviceFile(profileDir(profile)),
            prefs = { settings.layout.liveTv },
            editPrefs = { edit -> updateSettings { it.copy(layout = it.layout.copy(liveTv = edit(it.layout.liveTv))) } },
            allowed = { liveTvAllowed },
            write = { profileWrites.run(it) }
        )
    }

    /** The catalog a row's "See all" is showing. */
    val seeAll = DiscoverState(scope, client) {}

    fun openSeeAll(row: CatalogRow, title: String) {
        val catalog = DiscoverCatalog(row.addon, row.catalog)
        if (seeAll.selected?.key != catalog.key || seeAll.genre != row.filter?.filters?.genre) {
            seeAll.select(catalog, remember = false)
            // A filter row's See all keeps its genre.
            row.filter?.filters?.genre?.let(seeAll::selectGenre)
        }
        navigate(Screen.SeeAll(row.key, title))
    }

    /** A one-line message for the snackbar, cleared once shown. */
    var message: String? by mutableStateOf(null)

    /** A button on the snackbar while it shows [text]: [label] runs [run]. */
    class MessageAction(val text: String, val label: String, val run: () -> Unit)

    /** The button for [message], set with [messageWithAction]; cleared once shown. */
    var messageAction: MessageAction? by mutableStateOf(null)

    /** [text] on the snackbar with a [label] button that runs [run]. */
    fun messageWithAction(text: String, label: String, run: () -> Unit) {
        messageAction = MessageAction(text, label, run)
        message = text
    }

    /** "mpv isn't installed…", with Copy link for [link]. */
    fun reportMissingMpv(link: String) {
        messageWithAction(ExternalPlayer.missingMpvMessage(), "Copy link") {
            runCatching {
                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(link), null)
            }
                .onSuccess { message = "Link copied" }
                .onFailure { message = "Couldn't copy the link" }
        }
    }

    /** "Are you still watching?", shown in the player or over the app. */
    var stillWatching: StillWatchingPrompt? by mutableStateOf(null)
        private set

    /** "Default Player: Ask every time": the choice waiting for an answer. */
    var playerChoice: ((builtIn: Boolean?) -> Unit)? by mutableStateOf(null)
        private set

    /** A newer Fetch on GitHub, when About › Updates found one. */
    val updates = UpdateChecker(scope)

    // --- Limits (profile PIN and parental limits live in ProfilesState) ---

    private val screenTimeStore = screenTimeFile(profileDir(profile))
    /** Today's watched time on this profile, for its daily limit and bedtime. */
    var screenTime: ScreenTimeDay by mutableStateOf(Parental.today(screenTimeStore.load(), LocalDate.now()))
        private set
    /** Set when a limit stopped playback from starting; the UI shows "That's all for today". */
    var screenTimeBlock: ScreenTimeBlock? by mutableStateOf(null)
    /** Episodes Up Next has started in a row, for the autoplay cap. */
    private var autoplayRun = 0

    val limits: ProfileLimits get() = profiles.profiles.firstOrNull { it.id == profile.id }?.limits ?: profile.limits

    /** The website's rules for this profile when it is a kids profile there; they apply on top of [limits]. */
    val kidsRules: com.fetch.tv.core.parental.KidsRules?
        get() = profiles.profiles.firstOrNull { it.id == profile.id }.let { (it ?: profile).kidsRules }

    /**
     * Ratings from TMDB for titles whose addon gives none, as the TV app resolves them. Only
     * looked up while this profile has a rating limit.
     */
    val ratings = RatingsResolver(
        scope,
        TmdbCertificationClient(okhttp3.OkHttpClient(), apiKey = { settings.tmdbApiKey?.takeIf { it.isNotBlank() } ?: TmdbCredentials.load() }),
        CertificationCache(File(AppDirs.config, "certifications.json"))
    )

    /** The rating to judge [preview] by: the addon's, else TMDB's (asking TMDB if needed). */
    private fun ratingOf(id: String, type: String, addonRating: String?, addonCountry: String?): Pair<String?, String?> {
        if (addonRating != null) return addonRating to addonCountry
        val imdb = id.substringBefore(':').takeIf { it.startsWith("tt") } ?: return null to null
        val known = ratings.ratings[imdb]
        if (known == null && imdb !in ratings.ratings) ratings.request(listOf(imdb to type))
        return known?.rating to known?.country
    }

    /** The titles a parent hid from this profile or allowed on it. */
    val titleLists: com.fetch.desktop.parental.ProfileTitleLists get() = profiles.titleLists.listsFor(profile.id)

    /**
     * Whether this profile may see [preview]: never when a parent hid it, always when they allowed
     * it, only then in "Approved titles only" mode, otherwise by its rating (the addon's, else TMDB's).
     */
    fun allowed(preview: MetaPreview): Boolean = allowed(null, preview)

    fun allowed(meta: Meta?, preview: MetaPreview): Boolean {
        val imdb = meta?.imdbId ?: preview.imdbId
        return Parental.mayShow(limits, titleLists, kidsRules, preview.id, imdb, preview.apiType) {
            val (rating, country) = ratingOf(
                imdb ?: preview.id,
                preview.apiType,
                meta?.ageRating ?: preview.ageRating,
                meta?.country ?: preview.country
            )
            Parental.allows(limits, rating, country)
        }
    }

    private fun currentBlock(): ScreenTimeBlock? {
        screenTime = Parental.today(screenTime, LocalDate.now())
        return Parental.block(limits, screenTime, LocalDateTime.now(), kidsRules)
    }

    /** "More time (parent)": extra minutes today, or no limit for the rest of it. */
    fun addScreenTime(minutes: Int?) {
        screenTime = Parental.withMoreTime(Parental.today(screenTime, LocalDate.now()), minutes, System.currentTimeMillis())
        saveScreenTime()
        screenTimeBlock = null
    }

    /**
     * The parent PIN in front of Settings on a limited profile, as on TV: asked while the main
     * profile has one, then not again until Settings closes.
     */
    val parentGate = com.fetch.tv.core.parental.ParentPinGate(System::currentTimeMillis)

    /** Whether Settings is behind the main profile's PIN here. */
    val settingsGuarded: Boolean
        get() = com.fetch.tv.core.parental.ParentPinGate.guarded(profile.id, limits.isRestricted, profiles.primary.isLocked)

    private var screenTimeSaveFailed = false

    /** Saved every few seconds of playback, so a failure is said once until a save works again. */
    private fun saveScreenTime() {
        profileWrites.run {
            runCatching { screenTimeStore.save(screenTime) }
                .onSuccess { screenTimeSaveFailed = false }
                .onFailure {
                    if (!screenTimeSaveFailed) message = "Couldn't save today's screen time: ${it.message}. It may start over when the app restarts."
                    screenTimeSaveFailed = true
                }
        }
    }

    private fun countWatched(deltaMs: Long) {
        if (deltaMs <= 0) return
        screenTime = Parental.today(screenTime, LocalDate.now()).let { it.copy(watchedMs = it.watchedMs + deltaMs) }
        saveScreenTime()
        // "Stop right away at the limit": what's playing ends now. Without it, it may finish.
        if (kidsRules?.hardStop == true && screenTimeBlock == null) currentBlock()?.let {
            screenTimeBlock = it
            stopAllPlayback()
        }
    }

    /** Closes the built-in player and mpv's windows; each saves its position as it ends. */
    private fun stopAllPlayback() {
        closePlayer()
        externalPlayers.toList().forEach { runCatching { it.destroy() } }
    }

    /** The Movie Database: title page details, More like this, collections, people, studios. */
    val tmdb = TmdbState(
        scope,
        TmdbClient(okhttp3.OkHttpClient(), apiKey = { settings.tmdbApiKey?.takeIf { it.isNotBlank() } ?: TmdbCredentials.load() })
    ) { settings.tmdb }

    fun openPerson(member: MetaCastMember) {
        openPerson(member.tmdbId ?: return, member.name)
    }

    fun openPerson(tmdbId: Int, name: String) = navigate(Screen.Person(tmdbId, name))

    fun openEntity(company: MetaCompany, kind: TmdbEntityKind) {
        val id = company.tmdbId ?: return
        navigate(Screen.Entity(kind, id, company.name))
    }

    /**
     * Runs [action] with [preview]'s IMDb id in place of a `tmdb:` one when TMDB knows it, so
     * the library, watched marks and Trakt see the same title as everywhere else.
     */
    fun withImdbId(preview: MetaPreview, action: (MetaPreview) -> Unit) {
        val tmdbId = TmdbClient.parseTmdbId(preview.id) ?: return action(preview)
        scope.launch {
            val imdb = runCatching { tmdb.client.imdbId(tmdbId, preview.type == ContentType.SERIES) }.getOrNull()
            action(if (imdb == null) preview else preview.copy(id = imdb, imdbId = imdb))
        }
    }

    /** Fusion stream badges (Settings › Stream Selection › Stream badges), per profile. */
    val badges = StreamBadgesState(scope, File(profileDir(profile), "stream-badges.json"), onMessage = { message = it })

    /** The Fetch website as a tracking provider for this profile, while this computer is paired with one. */
    val websiteTracking = com.fetch.desktop.website.FetchWebsiteTracker(website, profile.id, scope)

    /** AniList and MyAnimeList for this profile: they hear of finished episodes, and a list can be imported. */
    val animeTracking = com.fetch.desktop.tracking.AnimeTrackingState(
        scope, com.fetch.desktop.tracking.AnimeTrackingStore(File(profileDir(profile), "anime-tracking.json")),
        com.fetch.tv.data.remote.http.OkHttpTransport(okhttp3.OkHttpClient()),
        onMessage = { message = it },
        addWatched = { ids ->
            val before = progress.watched.size
            storeProgress(WatchHistory.mergeRemote(progress, emptyList(), ids))
            progress.watched.size - before
        }
    )

    /** Trakt and Simkl for this profile (and MDBList and the Fetch website for scrobbles and watched marks). */
    val tracking = TrackingState(
        scope, TrackingStore(File(profileDir(profile), "tracking.json")), onMessage = { message = it },
        animeIdPreference = { settings.tracking.animeId },
        mdbList = { mdbListTracker },
        website = { websiteTracking },
        onSignedOut = { dropUnusedRemoteProgress() },
        outboxFile = com.fetch.desktop.tracking.trackerOutboxFile(profileDir(profile)),
        addonEpisodes = ::addonEpisodes,
        openEpisodes = { id -> detailMeta?.takeIf { it.id == id }?.videos },
        partialEpisodes = { servers.describesPartly(it) },
        nextUpWindow = { com.fetch.desktop.tracking.NextUpWindow(settings.tracking.continueWatchingDays, settings.nextUpFromFurthest) },
        anime = animeTracking
    )

    /** MDBList: the account's lists (Settings › MDBList) and ratings on title pages and the Home hero. */
    private val mdbListHttp = com.fetch.tv.data.mdblist.MdbListHttp(com.fetch.tv.data.remote.http.OkHttpTransport(okhttp3.OkHttpClient()), appVersion = AppInfo.version)
    val mdbListAccount = com.fetch.desktop.mdblist.MdbListAccountState(
        scope,
        com.fetch.desktop.mdblist.mdbListAccountFile(profileDir(profile)),
        com.fetch.tv.data.mdblist.MdbListAccountClient(mdbListHttp, com.fetch.desktop.mdblist.MdbListCredentials.clientId()),
        onMessage = { message = it }
    )

    /** MDBList's history, resume points and scrobbling for the connected account (in [tracking]). */
    val mdbListTracker = com.fetch.desktop.mdblist.MdbListTracker(
        mdbListAccount,
        com.fetch.desktop.mdblist.MdbListSyncClient(mdbListHttp),
        com.fetch.desktop.mdblist.mdbListSyncCacheFile(profileDir(profile))
    )

    /** Tracking › Import from another source: history copied from another service, or a Stremio account. */
    val historyImport = com.fetch.desktop.tracking.HistoryImportState(
        scope, tracking, mdbListTracker, websiteTracking,
        com.fetch.tv.data.stremio.StremioAccountClient(com.fetch.tv.data.remote.http.OkHttpTransport(okhttp3.OkHttpClient())),
        available = { com.fetch.desktop.ui.availableProgressSources(this) },
        effectiveSource = { watchProgressSource },
        progress = { progress },
        saveProgress = ::storeProgress,
        episodes = { id -> withContext(Dispatchers.IO) { client.meta(activeAddons, "series", id) }?.videos },
        onImported = ::syncTracking
    )

    val mdbListRatings = com.fetch.desktop.mdblist.MdbListRatingsState(
        scope,
        com.fetch.tv.data.mdblist.MdbListRatingsLookup(mdbListHttp),
        com.fetch.desktop.mdblist.MdbListRatingsCache(File(AppDirs.config, "mdblist-ratings.json")),
        settings = { settings.mdblist },
        accountConnected = { mdbListAccount.connected },
        accountAuth = { mdbListAccount.auth() }
    )

    /** Lists of your own here, and Trakt's, Simkl's and MDBList's lists (the Library's sources and Manage lists). */
    val lists = ListsState(
        scope,
        tracking,
        localListsFile(profileDir(profile)),
        libraryItems = { library.toList() },
        setInLibrary = { preview, on -> setInLocalLibrary(preview, on) },
        onMessage = { message = it },
        mdblist = mdbListAccount,
        onLocalListRenamed = { id, name -> collections.renameLocalList(id, name) },
        website = websiteTracking
    )

    /** Collections: Home rows of folders, each a page of sources, synced with the TV. */
    val collections: com.fetch.desktop.collections.CollectionsState = com.fetch.desktop.collections.CollectionsState(
        scope,
        com.fetch.desktop.collections.CollectionsStore.inProfile(profileDir(profile)),
        com.fetch.desktop.collections.CollectionSourceResolver(
            addons = { activeAddons },
            disabledAddons = { addons.filter { !it.enabled } },
            addonClient = client,
            tmdb = com.fetch.tv.data.collections.TmdbCollectionSources(tmdb.client),
            tmdbLanguage = { settings.tmdb.language },
            trakt = { id, type, page, limit, sortBy, sortHow ->
                tracking.withTraktPublic { publicListItems(it, id.toString(), type, page, limit, sortBy, sortHow) }
            },
            localLists = { lists.local },
            websiteList = { id, types -> com.fetch.desktop.website.FetchWebsiteState.shared.listItems(profile.id, id, types) }
        ),
        addons = { activeAddons },
        onMessage = { message = it },
        website = { websiteSync?.collections(profile.id) }
    )

    /** Home's extras: Ready tonight, Continue Watching artwork, TMDB on the hero, shuffle. */
    val homeExtras = com.fetch.desktop.home.HomeExtras(
        scope, client, { activeAddons },
        com.fetch.desktop.tmdb.MetaPreviewEnricher(tmdb.client) { settings.tmdb.language },
        { settings }, profileDir(profile),
        rankedSources = { type, id, name -> rank(streamsFor(type, id, name)) },
        autoPlayIsBestMatch = { settings.autoPlayMode == AutoPlayMode.BEST_MATCH }
    )

    /** The title page's IMDb episode ratings grid and Trakt comments. */
    val detailExtras = com.fetch.desktop.detail.DetailExtras(scope, tmdb.client, { tracking.credentials.traktClientId })

    /** The title "Manage lists" is open for. */
    var manageListsFor: MetaPreview? by mutableStateOf(null)

    /** Opens Manage lists for [preview], by its IMDb id when it has a `tmdb:` one. */
    fun manageLists(preview: MetaPreview) = withImdbId(preview) { manageListsFor = it }

    /** Watchlists from the connected accounts, shown as Library sources. */
    var remoteLists: Map<TrackingService, List<LibraryEntry>> by mutableStateOf(emptyMap())
        private set

    // --- Fetch website ---

    var accountSyncing by mutableStateOf(false)

    /** When the last sync with the Fetch website finished without an error, for Settings › Account. */
    var accountSyncedAt: Long? by mutableStateOf(null)
        private set

    /** Why the last sync with the Fetch website failed; null once one works. */
    var accountSyncError: String? by mutableStateOf(null)
        private set

    /** The sync running now (or last run), so closing the window can wait for it. */
    private var syncJob: Job? = null

    /** A sync was asked for while one ran; closing runs it after, so the last progress goes up. */
    private var syncAgain = false
        private set

    /**
     * A push was merged into a newer copy on the website while a sync ran past its pull: the
     * running sync runs once more when it ends, so the merged copy reaches this computer.
     */
    @Volatile
    private var followUpSync = false

    private fun syncAfterMerge() {
        if (syncJob?.isActive == true || accountSyncing) followUpSync = true else syncAccount()
    }

    /**
     * Syncs this profile with the Fetch website while this computer is paired with one: profiles,
     * addons, settings, Home layout and collections, as the TV's FetchWebsiteSyncService does.
     */
    fun syncAccount() {
        if (syncJob?.isActive == true) {
            syncAgain = true
            return
        }
        val paired = websiteSync ?: return
        if (accountSyncing) {
            syncAgain = true
            return
        }
        syncAgain = false
        syncJob = scope.launch {
            accountSyncing = true
            try {
                syncWebsite(paired)
                if (followUpSync) {
                    followUpSync = false
                    syncWebsite(paired)
                }
            } finally {
                accountSyncing = false
            }
        }
    }


    /** The website's side of the sync while this computer is paired with one; null otherwise. */
    private val websiteSync: com.fetch.desktop.website.FetchWebsiteSync?
        get() = website?.takeIf { it.isPaired }?.sync

    /** The badge settings the website last took; non-null while a change here hasn't reached it. */
    private var badgesBeforePush: com.fetch.tv.core.streams.StreamBadgeSettings? = null
    private var badgesPushJob: Job? = null

    /** One badge write to the website at a time, so an older value can never land after a newer one. */
    private val badgesPushMutex = kotlinx.coroutines.sync.Mutex()

    init {
        // Badge packs and how badges show sync through the settings blob, as on TV.
        badges.onChanged = { before, _ -> queueBadgesPush(before) }
        if (screenTimeStore.unreadable) message = "Couldn't read today's screen time, so it starts from zero."
        scope.launch {
            androidx.compose.runtime.snapshotFlow { profiles.problem }.collect { problem ->
                if (problem != null) message = listOfNotNull(message, profiles.takeProblem()).distinct().joinToString(" ")
            }
        }
        // A waiting change that couldn't be written to disk is lost on restart: say so once.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { website?.saveError }.collect { error ->
                if (error != null) {
                    message = "Couldn't save Fetch website sync state: $error. Changes made while offline may be lost if the app quits."
                }
            }
        }
    }

    /**
     * Pushes what changed in the stream badge settings, two seconds after the last change. The
     * change stays pending until the website takes it: a failed push is tried again on the next
     * sync, and a pull meanwhile doesn't apply the website's older copy.
     */
    private fun queueBadgesPush(before: com.fetch.tv.core.streams.StreamBadgeSettings) {
        val web = websiteSync ?: return
        if (badgesBeforePush == null) badgesBeforePush = before
        badgesPushJob?.cancel()
        badgesPushJob = scope.launch {
            delay(2_000)
            badgesPushMutex.withLock {
                val from = badgesBeforePush ?: return@withLock
                val now = badges.settings
                val diff = com.fetch.desktop.sync.RemoteStreamBadges.from(now)
                    .changedFrom(com.fetch.desktop.sync.RemoteStreamBadges.from(from))
                // A push that threw or wrote nothing (a locked profile) leaves the change pending.
                val pushed = diff == null || runCatching {
                    pushWebsiteSettings(web, com.fetch.desktop.sync.RemoteSharedSettings(streamBadges = diff))
                }.getOrDefault(false)
                // Only what was sent is acknowledged; an edit made during the push stays pending.
                if (pushed) badgesBeforePush = if (badges.settings == now) null else now
            }
        }
    }

    /** The Home layout the website last gave this profile, so a push keeps its titles. */
    private var websiteHome: com.fetch.desktop.addons.SyncHomeCatalogPayload? = null

    /**
     * Profiles, this profile's addons, Home layout, settings (Tracking's among them), API keys and
     * collections with the Fetch website, as the TV's FetchWebsiteSyncService does, then tells the
     * website how it went. Each is merged by the [SyncMerge] rules.
     */
    private suspend fun syncWebsite(web: com.fetch.desktop.website.FetchWebsiteSync) {
        var signedIn = false
        val error = try {
            if (web.checkSession()) {
                signedIn = true
                // False when this profile's slot went to another profile on the website: its data
                // here was cleared and the picker is back, so nothing more is synced for it.
                if (!syncWebsiteProfiles(web)) return
                syncWebsiteAddons(web)
                pullWebsiteHomeLayout(web)
                pullWebsiteSettings(web)
                syncWebsiteKeys(web)
                try {
                    collections.sync(web.collections(profile.id))
                } catch (_: WebsiteProfileLockedException) {
                    // A locked profile's collections can't be read until its PIN is entered here.
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Couldn't sync with the Fetch website: ${e.message}"
            e
        }
        if (signedIn) web.report(error, profile.id)
        // Signed out by the website mid-sync is neither: Settings › Account says so itself.
        if (error != null) accountSyncError = error.message ?: error.javaClass.simpleName
        else if (signedIn) {
            accountSyncError = null
            accountSyncedAt = System.currentTimeMillis()
        }
    }

    /**
     * The website's profiles replace the ones here; a website with none for this computer gets
     * ours. The first sync after pairing first adds the profiles only this computer has, so
     * pairing with an account that already has a profile (every new account does) doesn't drop
     * the rest of them. False when the profile open here was deleted or replaced on the website.
     */
    private suspend fun syncWebsiteProfiles(web: com.fetch.desktop.website.FetchWebsiteSync): Boolean {
        // A change here the website hasn't taken yet goes first: until it has, the website's
        // older list isn't applied over it (#1523). Not being able to send it fails the sync.
        profilePushLock.withLock { sendPendingProfiles(web) }
        var remote = web.profiles()
        if (web.needsInitialProfilePush) {
            val remoteSlots = remote.mapTo(HashSet()) { it.slot }
            val missing = profiles.profiles.filter { it.id !in remoteSlots }
            if (missing.isNotEmpty() && remote.isNotEmpty()) {
                web.pushProfiles(missing, profile.id)
                remote = web.profiles()
            }
            if (remote.isNotEmpty()) web.markInitialProfilePushDone()
        }
        if (remote.isEmpty()) {
            if (profile.isPrimary) {
                web.pushProfiles(profiles.profiles, profile.id)
                web.markInitialProfilePushDone()
            }
            return true
        }
        // Changed here while the list was read: that goes up first, and this list isn't applied.
        if (website?.pendingRevision(com.fetch.desktop.website.FetchWebsiteState.PENDING_PROFILES) != null) return true
        // A profile deleted on the website, or whose slot it gave to another profile since this
        // computer last looked, takes its data here with it, so the profile in that slot next
        // doesn't inherit the old one's history, settings, addons, PIN or limits (#1521).
        val known = website?.slotProfileIds.orEmpty()
        val replaced = web.replacedSlots(remote)
        val merged = com.fetch.desktop.website.FetchWebsiteMappings.mergeProfiles(profiles.profiles.filter { it.id !in replaced }, remote)
        val gone = profiles.profiles.filter { local -> local.id in replaced || (local.id in known && merged.none { it.id == local.id }) }
        // Its changes waiting to go up were made to the old profile: they mustn't reach the new one.
        gone.forEach { old -> website?.dropPending(old.id) }
        // This profile is going: stop its writes and let the progress writer finish before its
        // folder is deleted, so a write can't recreate the folder afterwards (#1535).
        if (gone.any { it.id == profile.id && !it.isPrimary }) profileWrites.closeAndDrain()
        // Not all gone: the slot stays known as the old profile's, so the next pull tries again.
        if (!profiles.clearData(gone)) throw IllegalStateException("Couldn't remove the files of a profile deleted on the Fetch website")
        profiles.applyFromServer(merged)
        web.agreeProfiles(remote)
        return gone.none { it.id == profile.id && !it.isPrimary }
    }

    /** Orders profile pushes, and keeps the sync's pull from landing in the middle of one. */
    private val profilePushLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends this computer's profiles when a change here hasn't reached the website, and marks it
     * taken; one made again meanwhile stays pending. A profile the website won't add from the one
     * in use here is said so and dropped, as before, rather than kept pending for ever.
     */
    private suspend fun sendPendingProfiles(web: com.fetch.desktop.website.FetchWebsiteSync) {
        val website = website ?: return
        val revision = website.pendingRevision(com.fetch.desktop.website.FetchWebsiteState.PENDING_PROFILES) ?: return
        try {
            web.pushProfiles(profiles.profiles, profile.id)
        } catch (e: FetchWebsiteException) {
            if (e.isProfileLockedForEdit) {
                message = "${e.lockedProfileName} is PIN-protected on the Fetch website. Open it on this computer and enter its PIN to change it here."
            } else if (e.needsParentalAuthority) {
                message = e.message ?: "The Fetch website won't add that profile from this one"
            } else {
                throw e
            }
        }
        website.clearPending(com.fetch.desktop.website.FetchWebsiteState.PENDING_PROFILES, revision)
    }

    /**
     * The website's addon list applies here; one it never had for this profile is given ours, as
     * on TV. A change here the website hasn't taken yet goes first, and until it has, the
     * website's older list isn't applied over it (#1523).
     */
    private suspend fun syncWebsiteAddons(web: com.fetch.desktop.website.FetchWebsiteSync) = addonPushLock.withLock {
        val ownList = profile.isPrimary || !profile.usesPrimaryAddons
        if (ownList && !sendPendingAddons(web)) return@withLock
        val list = web.addons(addonProfileId) ?: return@withLock
        if (list.everSet) {
            // Also the main profile's own change, when this profile shares its list.
            val pending = com.fetch.desktop.website.FetchWebsiteState.pendingKey(com.fetch.desktop.website.FetchWebsiteState.PENDING_ADDONS, addonProfileId)
            if (website?.pendingRevision(pending) == null) {
                applyAccountAddons(list.addons)
                web.agreeAddons(addonProfileId)
            }
            return@withLock
        }
        if (ownList) web.pushAddons(profile.id) { SyncMerge.addonsToPush(store.load(), emptyList(), store.loadDisabled()) }
    }

    /** Addons removed here that the website hasn't been told about yet, kept out of every retry. */
    private val removedAddons = mutableSetOf<String>()

    private val addonsPendingKey: String get() = com.fetch.desktop.website.FetchWebsiteState.pendingKey(com.fetch.desktop.website.FetchWebsiteState.PENDING_ADDONS, profile.id)

    /**
     * Sends the addon list when a change here hasn't reached the website, under [addonPushLock].
     * The list and switches are read as it runs, so the last push carries the latest state; it
     * is based on the list this computer last agreed on with the website, and merged with a
     * newer one there (#1522), which a sync then brings here. False when nothing could be
     * written (a locked profile); throws when the website can't be reached. Either way the
     * change stays pending.
     */
    private suspend fun sendPendingAddons(web: com.fetch.desktop.website.FetchWebsiteSync, removed: Set<String> = emptySet()): Boolean {
        val website = website ?: return true
        val revision = website.pendingRevision(addonsPendingKey) ?: return true
        // The saved list, not the loaded one: at start-up a sync can run before the addons have
        // loaded, and an edit here is saved before it is pushed.
        val urls = store.load()
        val disabled = store.loadDisabled()
        val removedHere = synchronized(removedAddons) { removedAddons.addAll(removed); removedAddons.toSet() }
        val pushed = web.pushAddons(profile.id) { agreed -> SyncMerge.addonsToPush(urls, agreed, disabled, removedHere) } ?: return false
        website.clearPending(addonsPendingKey, revision)
        synchronized(removedAddons) { removedAddons.removeAll(removedHere) }
        if (pushed == com.fetch.desktop.website.WebsitePush.MERGED) syncAfterMerge()
        return true
    }

    private fun installedAddonIds(): Set<String> = addons.mapTo(HashSet()) { it.id }

    /** The website's Home row order and hidden rows apply here; one it never had is given ours. */
    private suspend fun pullWebsiteHomeLayout(web: com.fetch.desktop.website.FetchWebsiteSync) {
        // A change here still waiting to go (its half-second delay) or that didn't reach the
        // website goes first; until it has, the website's older layout isn't applied (#1523).
        if (homeCatalogPush?.isActive == true) return
        // Before the addons have loaded, Home's catalogs aren't known yet: a push would drop
        // their rows, and a pull couldn't place them. The next sync does both.
        if (addonsLoading) return
        if (!homePushLock.withLock { sendPendingHomeLayout(web) }) return
        val local = com.fetch.desktop.addons.HomeCatalogSync.payload(syncableCatalogs, settings, websiteHome, collections.collections.map { it.id })
        val payload = web.pullHomeLayout(profile.id, local, installedAddonIds()) ?: return
        if (website?.pendingRevision(homePendingKey) != null) return
        websiteHome = payload
        applyingFromServer = true
        try {
            // The website's layout has no "Hide unreleased"; that stays with the settings blob.
            updateSettings { com.fetch.desktop.addons.HomeCatalogSync.apply(it, payload, hasHideUnreleased = false) }
        } finally {
            applyingFromServer = false
        }
        web.agreeHomeLayout(profile.id)
    }

    /** The website's settings blob applies here; one it never had is given ours. */
    private suspend fun pullWebsiteSettings(web: com.fetch.desktop.website.FetchWebsiteSync) {
        val pushesBeforeRead = settingsPushes
        val remote = web.settings(profile.id) ?: return
        if (remote.version == 0) {
            // Under the badge lock, with the badges read inside it: a debounced badge push can't
            // land before this and be overwritten by an older copy. Nothing there to keep: all of
            // ours goes, whatever an earlier sync left as the base.
            badgesPushMutex.withLock {
                val sent = badges.settings
                val written = pushWebsiteSettings(
                    web,
                    settings.toRemoteSharedSettings().copy(streamBadges = com.fetch.desktop.sync.RemoteStreamBadges.from(sent)),
                    replace = true,
                )
                if (written && badges.settings == sent) badgesBeforePush = null
            }
            return
        }
        val shared = com.fetch.desktop.sync.SyncSettingsBlob.sharedSettings(remote.settings)
        val scope = web.profileId(profile.id)?.let(::settingsBaseScope)
        settingsBaseMutex.withLock {
            // A push that landed after the read wrote newer settings than the copy read, and left
            // a newer base: taking in the older copy would undo it here, and saving it as the base
            // would hide this computer's next change from the website. The next sync reads again.
            if (settingsPushes != pushesBeforeRead) return
            applyingFromServer = true
            try {
                updateSettings { shared.applyTo(it) }
                // A badge change still waiting to go out wins over the website's older copy, and
                // is tried again now if an earlier push of it failed.
                val pendingBadges = badgesBeforePush
                if (pendingBadges == null) shared.streamBadges?.let(badges::applyRemote)
                else if (badgesPushJob?.isActive != true) queueBadgesPush(pendingBadges)
            } finally {
                applyingFromServer = false
            }
            // What was just taken in is what the next push compares this computer's settings with.
            if (scope == null) return
            val slice = com.fetch.desktop.sync.SyncSettingsBlob.sharedSlice(remote.settings)
            // A badge change still on its way was made against the old badge rules: the base keeps
            // them until that push lands, so the website's packs read in here merge with it rather
            // than look removed on this computer.
            val next = if (badgesBeforePush != null) {
                com.fetch.desktop.sync.SyncSettingsBlob.withBadgeRulesOf(slice, settingsBase.load(scope))
            } else {
                slice
            }
            saveSettingsBase(settingsBase, scope, next)
        }
    }

    /**
     * What the last settings sync with the website agreed on, so a push sends only what changed
     * here and keeps what the website or a TV changed meanwhile (#1187).
     */
    private val settingsBase = com.fetch.desktop.sync.SharedSettingsBaseStore(File(profileDir(profile), SETTINGS_BASE_FILE))
    private val settingsBaseMutex = kotlinx.coroutines.sync.Mutex()

    private fun settingsBaseScope(websiteProfileId: String): String? =
        website?.session?.serverUrl?.let { com.fetch.desktop.sync.ProviderKeyBaseStore.scope(it, websiteProfileId) }

    /** Best effort: without it, the next push compares with an older base, or writes as before. */
    private fun saveSettingsBase(store: com.fetch.desktop.sync.SharedSettingsBaseStore, scope: String, base: JsonObject) {
        val write = { try { store.save(scope, base) } catch (_: Exception) {} }
        if (store === settingsBase) profileWrites.run(write) else write()
    }

    /**
     * Pushes [shared] to this profile's blob on the website, merged against the last sync's base,
     * then keeps the base the push leaves. With [replace], [shared] is written whole, base or not.
     * False when nothing was written (no website profile, or a locked one).
     */
    private suspend fun pushWebsiteSettings(
        web: com.fetch.desktop.website.FetchWebsiteSync,
        shared: com.fetch.desktop.sync.RemoteSharedSettings,
        replace: Boolean = false,
    ): Boolean = settingsBaseMutex.withLock {
        val result = web.pushSharedSettings(profile.id, shared) { id ->
            if (replace) null else settingsBaseScope(id)?.let(settingsBase::load)
        } ?: return false
        settingsBaseScope(result.profileId)?.let { saveSettingsBase(settingsBase, it, result.base) }
        settingsPushes++
        true
    }

    /** Pushes written so far, under [settingsBaseMutex]: a pull that read before one landed is stale. */
    private var settingsPushes = 0

    fun start() {
        scope.launch {
            reloadAddons()
            // Caught-up shows are checked for new episodes now and every few hours.
            while (true) {
                refreshAiring()
                delay(AIRING_RECHECK_MS)
            }
        }
        // Updates: now, then every few hours for a Fetch left running, with a system notification
        // for a version the background check finds (the banner alone is easy to miss then).
        scope.launch {
            if (settings.checkForUpdates) updates.check(beta = settings.betaUpdates)
            while (true) {
                delay(UPDATE_RECHECK_MS)
                if (settings.checkForUpdates) updates.check(beta = settings.betaUpdates, notify = true)
            }
        }
        scope.launch { liveTv.watchReminders() }
        // A media server added, removed or switched, or limits set: Live TV's sources with it.
        scope.launch {
            androidx.compose.runtime.snapshotFlow { servers.enabled.map { it.id } to liveTvAllowed }.collect { liveTv.refreshSources() }
        }
        syncAccount()
        // Tracker writes that didn't get through last time.
        tracking.outbox?.drain()
        // Trakt and Simkl: now, then every few minutes while Fetch runs (the website polls on its own).
        scope.launch {
            syncTracking()
            while (true) {
                delay(TRACKING_SYNC_INTERVAL_MS)
                syncTracking()
            }
        }
        servers.refreshRows()
        refreshServerFilterRows()
        syncServers()
    }

    /**
     * [id]'s episodes as the addons list them, for Trakt's numbering; null when none could say in
     * time. A sync at start-up waits for the addons.
     */
    private suspend fun addonEpisodes(id: String, type: String): List<Video>? =
        kotlinx.coroutines.withTimeoutOrNull(ADDON_EPISODES_TIMEOUT_MS) {
            while (addonsLoading) delay(100)
            withContext(Dispatchers.IO) { client.meta(activeAddons, type, id) }
        }?.videos

    /** When [syncTracking] last ran, for the throttle on window focus. */
    @Volatile private var lastTrackingSyncAtMs: Long? = null

    /**
     * The window got focus: Trakt and Simkl are synced again unless that happened in the last
     * [com.fetch.desktop.tracking.FOCUS_SYNC_MIN_GAP_MS], so progress made on the TV meanwhile
     * shows up without waiting for the next periodic sync.
     */
    fun syncTrackingOnFocus() {
        if (!com.fetch.desktop.tracking.trackingSyncDueOnFocus(lastTrackingSyncAtMs, System.currentTimeMillis())) return
        if (tracking.connected.isEmpty()) return
        syncTracking()
    }

    /** Pulls Continue Watching, watched history and watchlists from Trakt, Simkl, MDBList and the Fetch website. */
    fun syncTracking() {
        lastTrackingSyncAtMs = System.currentTimeMillis()
        scope.launch {
            if (websiteTracking.paired) {
                websiteTracking.refresh(force = true)
                applyWebsiteTracking()
            }
            // MDBList's and the website's lists load even when Trakt and Simkl aren't connected.
            val snapshot = tracking.sync() ?: return@launch lists.refresh()
            applyTrackingSnapshot(snapshot)
            remoteLists = snapshot.watchlists
            lists.refresh()
        }
    }

    /**
     * Takes a sync into Continue Watching by Settings › Tracking › Watch progress source: that
     * source's resume points (the newest per title) and everyone's watched marks; then, when the
     * source is Trakt or Simkl and its sync completed, its Next Up from watched history, and its
     * resume points that are gone there or now watched leave.
     */
    private fun applyTrackingSnapshot(snapshot: TrackingSnapshot) {
        dropProgressOfFormerSource()
        val source = watchProgressSource
        val playback = com.fetch.desktop.tracking.playbackForSource(snapshot.playback, source, com.fetch.desktop.ui.availableProgressSources(this))
            .groupBy { it.contentId }.map { (_, entries) -> entries.maxBy { it.lastWatched } }
        var merged = WatchHistory.mergeRemote(progress, playback, snapshot.watchedIds)
        val service = TrackingService.entries.firstOrNull { it.name == source.name }
        val remote = service?.let { snapshot.synced[it] }
        if (service != null && remote != null) {
            val key = service.name.lowercase()
            val remoteVideoIds = snapshot.playback.filter { it.source == key }.mapTo(mutableSetOf()) { it.videoId }
            with(TrackingState) {
                merged = WatchHistory.pruneRemote(merged, key, remoteVideoIds, remote.videoIds(), remote.watchedAt)
                // Only shows inside the Continue Watching window: older ones wouldn't show, and
                // each one's episode list is read.
                val days = settings.tracking.continueWatchingDays
                val cutoff = if (days <= 0) Long.MIN_VALUE else System.currentTimeMillis() - days * 86_400_000L
                merged = WatchHistory.mergeNextUp(merged, remote.nextUp(settings.nextUpFromFurthest).filter { it.at >= cutoff })
            }
        }
        if (merged == progress) return
        val moved = WatchHistory.changedCaughtUp(progress, merged)
        storeProgress(merged)
        // A show that moved on there finds its next episode now, not at the next airing check.
        if (moved.isNotEmpty()) scope.launch { refreshAiring(force = moved) }
    }

    /** Settings › Tracking › Watch progress source as it applies: the chosen one while connected, else the first connected. */
    val watchProgressSource: com.fetch.desktop.tracking.WatchProgressSourceOption
        get() = com.fetch.desktop.tracking.effectiveProgressSource(settings.tracking.progress, com.fetch.desktop.ui.availableProgressSources(this))

    /** The effective watch progress source Continue Watching was last filled by; null before the first. */
    @Volatile private var appliedProgressSource: com.fetch.desktop.tracking.WatchProgressSourceOption? = null

    /**
     * The effective source can change without a sign-out here or a change in Settings (the chosen
     * service connected again, or its pairing gone): before taking in a sync, the former source's
     * resume points leave as [dropUnusedRemoteProgress] would have dropped them then.
     */
    private fun dropProgressOfFormerSource() {
        val current = watchProgressSource
        val last = appliedProgressSource
        if (last != null && last != current) dropUnusedRemoteProgress() else appliedProgressSource = current
    }

    /**
     * After a sign-out or a change of watch progress source: resume points from services that
     * no longer fill Continue Watching leave it (entries from here always stay).
     */
    private fun dropUnusedRemoteProgress() {
        val available = com.fetch.desktop.ui.availableProgressSources(this)
        val source = com.fetch.desktop.tracking.effectiveProgressSource(settings.tracking.progress, available)
        appliedProgressSource = source
        val keep = source.takeIf { it in available }?.name?.lowercase()
        val dropped = WatchHistory.dropRemoteSources(progress, keep)
        if (dropped != progress) storeProgress(dropped)
    }

    /**
     * Reads the Fetch website again unless the last read is under a minute old (with [force],
     * always), and takes in what changed there. Called on start, when the window gets focus, and
     * every minute while it has it ([followWebsiteTracking]), as the TV polls while it shows it.
     */
    suspend fun refreshWebsiteTracking(force: Boolean = false) {
        if (websiteTracking.paired && websiteTracking.refresh(force)) applyWebsiteTracking()
    }

    /** [refreshWebsiteTracking] every minute, until cancelled (the window losing focus). */
    suspend fun followWebsiteTracking() {
        if (website == null) return
        while (true) {
            refreshWebsiteTracking()
            delay(com.fetch.desktop.website.FetchWebsiteTracker.POLL_INTERVAL_MS)
        }
    }

    /** The website keeps this profile's resume points: it is the chosen watch progress source, and paired. */
    private val websiteKeepsProgress: Boolean
        get() = websiteTracking.paired && watchProgressSource == com.fetch.desktop.tracking.WatchProgressSourceOption.FETCH_WEBSITE

    /**
     * Takes the website's watch state into Continue Watching and watched marks: its watched titles
     * always, as Trakt's and Simkl's are; its resume points by the watch progress source rules
     * ([com.fetch.desktop.tracking.playbackForSource]); its Next Up while it is the source.
     */
    private fun applyWebsiteTracking() {
        if (websiteTracking.snapshot == null) return
        dropProgressOfFormerSource()
        val projection = websiteTracking.progress
        val playback = com.fetch.desktop.tracking.playbackForSource(
            FetchWebsiteProgress.entries(projection),
            watchProgressSource,
            com.fetch.desktop.ui.availableProgressSources(this)
        )
        val nextUp = if (websiteKeepsProgress) FetchWebsiteProgress.nextUp(projection, settings.nextUpFromFurthest) else emptyList()
        val merged = FetchWebsiteProgress.merge(progress, playback, FetchWebsiteProgress.watchedIds(projection), nextUp, FetchWebsiteProgress.movieWatchedAt(projection))
        if (merged == progress) return
        val moved = WatchHistory.changedCaughtUp(progress, merged)
        storeProgress(merged)
        // A show the website moved on finds its next episode now, not at the next airing check.
        if (moved.isNotEmpty()) scope.launch { refreshAiring(force = moved) }
    }

    /** Jellyfin, Emby and Plex: sources, Home rows and their Continue Watching. */
    val servers = ServersState(scope, ServersStore(File(addonsDir(profile), "servers.json")), onMessage = { message = it }, onChanged = { search.sourcesChanged() })

    /** Merges what you were watching on your media servers into Continue Watching. */
    fun syncServers() {
        if (servers.enabled.isEmpty()) return
        scope.launch {
            val resume = servers.resume()
            if (resume.isNotEmpty()) storeProgress(WatchHistory.mergeRemote(progress, resume, emptySet()))
        }
    }

    /** Settings › Advanced: the speed of the last played stream's server. */
    val speedTest = com.fetch.desktop.checks.StreamSpeedState(scope)

    /** Settings › Check everything. */
    val checks = com.fetch.desktop.checks.CheckEverythingState(scope, object : com.fetch.desktop.checks.CheckProbes {
        private val clock = com.fetch.desktop.checks.ClockReader()

        override suspend fun sources(): List<com.fetch.desktop.checks.ProbeAnswer> {
            val disabled = store.loadDisabled()
            val answers = com.fetch.desktop.checks.probeEach(activeAddons, { it.displayName }) { addon ->
                withContext(Dispatchers.IO) { client.fetchAddon(addon.baseUrl) }
            }
            // Those that didn't answer at start-up have no name yet, only their address.
            val unreachable = unreachableAddons.map { it.first }.filter { it !in disabled }
            return answers + com.fetch.desktop.checks.probeEach(unreachable, { com.fetch.desktop.ui.displayHost(it) }) { url ->
                withContext(Dispatchers.IO) { client.fetchAddon(url) }
            }
        }

        override suspend fun sync(): com.fetch.desktop.checks.SyncProbe {
            fun signedOut() = if (website?.file?.signedOutByWebsite == true) com.fetch.desktop.checks.SyncProbe.SIGNED_OUT else com.fetch.desktop.checks.SyncProbe.NOT_SET_UP
            if (website?.isPaired != true) return signedOut()
            syncAccount()
            syncJob?.join()
            return when {
                !website.isPaired -> signedOut()
                accountSyncError != null -> com.fetch.desktop.checks.SyncProbe.UNREACHABLE
                else -> com.fetch.desktop.checks.SyncProbe.IN_SYNC
            }
        }

        override suspend fun servers() = com.fetch.desktop.checks.probeEach(servers.enabled, { it.name }) { servers.probe(it) }

        override suspend fun trackers(): List<Pair<String, com.fetch.desktop.checks.TrackerProbe>> = kotlinx.coroutines.coroutineScope {
            val unreachable = com.fetch.desktop.checks.TrackerProbe.UNREACHABLE
            val connected = tracking.connected.map { service ->
                async { service.label to (withTimeoutOrNull(com.fetch.desktop.checks.PROBE_TIMEOUT_MS) { tracking.check(service) } ?: unreachable) }
            }
            val mdblist = if (mdbListAccount.connected) async {
                com.fetch.desktop.checks.CheckEverythingState.MDBLIST to
                    (withTimeoutOrNull(com.fetch.desktop.checks.PROBE_TIMEOUT_MS) { mdbListAccount.check() } ?: unreachable)
            } else null
            (connected + listOfNotNull(mdblist)).awaitAll()
        }

        override suspend fun freeBytes(): Long? = withContext(Dispatchers.IO) {
            // The folder is made on the first save, and a missing path reads as 0.
            generateSequence(com.fetch.desktop.data.AppDirs.config) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace
        }

        override suspend fun clock() = clock.read()
    })

    // --- YouTube ---

    /** YouTube for this profile (its sign-in, feeds and playback); see [YouTubeState]. */
    val youtube = YouTubeState(
        scope,
        object : YouTubeHost {
            override val playerSettings get() = settings.player
            override val youTubeSettings get() = settings.youtube
            override val restricted get() = limits.isRestricted
            override fun message(text: String) { message = text }
            override suspend fun chooseBuiltIn(): Boolean? {
                if (!LibMpv.available) return false
                if (playerSession != null) return true
                if (!settings.player.askPlayer) return settings.player.builtInPlayer
                val answer = kotlinx.coroutines.CompletableDeferred<Boolean?>()
                playerChoice = { choice ->
                    playerChoice = null
                    answer.complete(choice)
                }
                return answer.await()
            }
            override suspend fun openBuiltInPlayer(): PlayerSession? = obtainPlayerSession()
            override val currentPlayer get() = playerSession
            override fun closePlayer() = this@AppState.closePlayer()
            override fun openBrowse(target: com.fetch.tv.data.youtube.YouTubeBrowseTarget) = navigate(Screen.YouTubeBrowse(target))
        },
        com.fetch.desktop.youtube.youTubeAuthFile(profileDir(profile)),
        com.fetch.desktop.youtube.youTubeDataFile(profileDir(profile))
    )

    // --- Navigation ---

    fun navigate(to: Screen) {
        if (to == screen) return
        // Coming back to a page never re-triggers its auto-play.
        backStack.addLast(screen.let { if (it is Screen.Detail) it.copy(autoPlay = false) else it } to place)
        show(to)
    }

    fun back() {
        // The fetching panel first: Play stops waiting, the page stays.
        if (extras.autoPlayWaiting) return stopAutoPlayWait()
        if (sourcesPanelOpen) {
            sourcesPanelOpen = false
            return
        }
        val current = screen
        // An open Home folders editor steps out one level, asking first when it has changes (#892).
        if (current.editsCollections() && collectionDrafts.back()) return
        val settingsParent = (current as? Screen.Settings)?.page?.parent
        if (backStack.isEmpty() && settingsParent != null) {
            show(Screen.Settings(settingsParent))
            return
        }
        backStack.removeLastOrNull()?.let { (to, at) ->
            at.comeBack()
            show(to, at)
        }
    }

    val canGoBack: Boolean
        get() = sourcesPanelOpen || backStack.isNotEmpty() ||
            (screen as? Screen.Settings)?.page?.parent != null ||
            (screen.editsCollections() && collectionDrafts.isOpen)

    /**
     * The Home folders editor's drafts (#892), kept here rather than in the page so leaving it
     * (a rail click, a search, another page) doesn't lose them.
     */
    val collectionDrafts = com.fetch.desktop.ui.CollectionEditorDrafts()

    private fun Screen.editsCollections(): Boolean =
        this is Screen.Settings && page == SettingsPage.COLLECTIONS

    fun openSection(section: Screen) {
        backStack.clear()
        show(section, if (section == screen) place else com.fetch.desktop.ui.PagePlace())
    }

    private fun show(to: Screen, at: com.fetch.desktop.ui.PagePlace = com.fetch.desktop.ui.PagePlace()) {
        screen = to
        place = at
        sourcesPanelOpen = false
        stopAutoPlayWait()
        when (to) {
            is Screen.Detail -> {
                autoPlayPending = to.autoPlay
                loadDetail(to.preview, to.videoId)
            }
            is Screen.Person -> tmdb.loadPerson(to.tmdbId)
            is Screen.Entity -> tmdb.openEntity(to.kind, to.tmdbId, to.name)
            is Screen.Folder -> collections.openFolder(to.collectionId, to.folderId)
            else -> Unit
        }
    }

    // --- Settings ---

    fun updateSettings(change: (DesktopSettings) -> DesktopSettings) {
        val before = settings
        val after = change(before)
        if (after == before) return
        settings = after
        profileWrites.run {
            try {
                settingsStore.save(after)
            } catch (e: Exception) {
                message = "Couldn't save settings: ${e.message}"
            }
        }
        if (after.rankingRules != before.rankingRules) rerankSources()
        if (!applyingFromServer && (after.catalogOrder != before.catalogOrder ||
                after.disabledCatalogs != before.disabledCatalogs || after.hideUnreleased != before.hideUnreleased ||
                after.layout.homeOrder != before.layout.homeOrder)) {
            pushHomeCatalogs()
        }
        if (!applyingFromServer) queueSettingsPush(before)
        // One restored or played on another device brings its card back here.
        if (applyingFromServer && after.nextUpDismissals != before.nextUpDismissals) returnUndismissed()
        // A new watch progress source (here or synced from another device) refills Continue Watching.
        if (after.tracking.watchProgressSource != before.tracking.watchProgressSource) {
            dropUnusedRemoteProgress()
            syncTracking()
        }
    }

    // --- Fetch website: settings, addons, profiles ---

    /** What the last key sync left, so the next can tell a key changed here from one changed elsewhere. */
    private val providerKeyBase = com.fetch.desktop.sync.ProviderKeyBaseStore(File(profileDir(profile), "synced-keys.json"))
    private val providerKeyMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * The API keys typed into Settings (TMDB, MDBList, Anime-Skip, IntroDB) follow the profile:
     * the website's fill in what this computer lacks, and one changed or cleared here goes there
     * ([com.fetch.desktop.sync.ProviderKeySync.merge]). A website from before it kept keys is skipped.
     */
    private suspend fun syncWebsiteKeys(web: com.fetch.desktop.website.FetchWebsiteSync) {
        val server = website?.session?.serverUrl ?: return
        providerKeyMutex.lock()
        try {
            val keys = { com.fetch.desktop.sync.ProviderKeySync.keysOf(settings) }
            val scope = { id: String -> com.fetch.desktop.sync.ProviderKeyBaseStore.scope(server, id) }
            val result = web.syncProviderKeys(profile.id, keys) { id -> providerKeyBase.load(scope(id)) } ?: return
            // A key typed while the save was on its way keeps its newer value, and goes up next.
            val after = com.fetch.desktop.sync.ProviderKeySync.afterSync(keys(), result.read, result.merged.local)
            if (after != keys()) {
                applyingFromServer = true
                try {
                    updateSettings { com.fetch.desktop.sync.ProviderKeySync.applyTo(it, after) }
                } finally {
                    applyingFromServer = false
                }
            }
            profileWrites.run { providerKeyBase.save(scope(result.profileId), result.merged.base) }
        } finally {
            providerKeyMutex.unlock()
        }
    }

    private var applyingFromServer = false
    private var settingsBeforePush: DesktopSettings? = null
    private var settingsPushJob: Job? = null

    /** Pushes what changed in the shared settings, two seconds after the last change. */
    private fun queueSettingsPush(before: DesktopSettings) {
        // Paired with a Fetch website, the settings go there, as on TV.
        val web = websiteSync ?: return
        if (settingsBeforePush == null) settingsBeforePush = before
        settingsPushJob?.cancel()
        settingsPushJob = scope.launch {
            delay(2_000)
            val from = settingsBeforePush ?: return@launch
            val pushing = settings
            val keysChanged = com.fetch.desktop.sync.ProviderKeySync.keysOf(pushing) != com.fetch.desktop.sync.ProviderKeySync.keysOf(from)
            val diff = pushing.toRemoteSharedSettings().changedFrom(from.toRemoteSharedSettings())
            val pushed = diff == null || try {
                pushWebsiteSettings(web, diff)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            // Only what this push carried is settled. Until then the changes stay pending, so a
            // newer change that cancels this job (even while it waits for a badge push to finish)
            // is sent together with them; one made while it was out stays pending on its own.
            if (pushed && settingsBeforePush === from) settingsBeforePush = if (settings == pushing) null else pushing
            // A key typed or cleared here goes to the website for the profile's other devices.
            if (keysChanged) {
                try {
                    syncWebsiteKeys(web)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The next sync tries again: the change is still "newer here" until one succeeds.
                }
            }
        }
    }

    /**
     * The Fetch website's side of "Copy settings", run after the copy on this computer. Not
     * paired, the copy stays on this computer.
     */
    fun copyProfileSetupOnServer(source: DesktopProfile, target: DesktopProfile) {
        websiteSync?.let { web -> copyProfileSetupOnWebsite(web, source, target) }
    }

    /**
     * "Copy settings" while paired with a Fetch website: [source]'s settings go into [target]'s
     * blob there, so the next sync doesn't bring [target]'s old ones back. Limits stay each profile's.
     */
    private fun copyProfileSetupOnWebsite(web: com.fetch.desktop.website.FetchWebsiteSync, source: DesktopProfile, target: DesktopProfile) {
        if (source.id == target.id) return
        // The copy below carries everything the queued push would.
        if (target.id == profile.id) {
            settingsPushJob?.cancel()
            settingsBeforePush = null
        }
        scope.launch {
            try {
                val from = if (source.id == profile.id) settings else settingsFile(profileDir(source)).load().migrated()
                // Written whole: the copy replaces [target]'s settings there as it did here.
                settingsBaseMutex.withLock {
                    // What each profile hid and pinned is its own, as in the copy on this computer.
                    val copied = from.toRemoteSharedSettings().let { all ->
                        all.copy(
                            hiddenTitles = null, nextUpDismissals = null,
                            layoutValues = all.layoutValues?.minus("layout_settings/pinned_home_catalog_keys")
                        )
                    }
                    val result = web.pushSharedSettings(target.id, copied) ?: return@launch
                    val store = if (target.id == profile.id) settingsBase else {
                        com.fetch.desktop.sync.SharedSettingsBaseStore(File(profileDir(target), SETTINGS_BASE_FILE))
                    }
                    settingsBaseScope(result.profileId)?.let { saveSettingsBase(store, it, result.base) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Settings copied on this computer, but the Fetch website didn't take them: ${e.message}"
            }
        }
    }

    // --- Backup and restore (the TV's file; DesktopBackup) ---

    /** Every profile's backup as the file's text, and the names of those left out for want of a PIN. */
    fun exportBackup(includeAddons: Boolean): Pair<String, List<String>> {
        val (included, left) = profiles.profiles.partition { DesktopBackup.mayUse(it, profile, profiles.primary) }
        val document = TvBackupFormat.write(
            included.map { DesktopBackup.toBackup(it, backupDataOf(it)) }, includeAddons, left.map { it.name }, System.currentTimeMillis()
        )
        return document.toString() to left.map { it.name }
    }

    private fun backupDataOf(target: DesktopProfile): DesktopBackup.ProfileData {
        val open = target.id == profile.id
        val dir = profileDir(target)
        val addonStore = AddonStore(File(addonsDir(target), "addons.json"))
        return DesktopBackup.ProfileData(
            settings = if (open) settings else settingsFile(dir).load().migrated(),
            badges = if (open) badges.settings else StreamBadgesState(scope, File(dir, "stream-badges.json")).settings,
            progress = if (open) progress else progressFile(dir).load(),
            library = if (open) library.toList() else libraryFile(dir).load().items,
            addons = addonStore.load(),
            disabledAddons = addonStore.loadDisabled(),
            titleLists = profiles.titleLists.listsFor(target.id)
        )
    }

    /**
     * Restores a backup's [text], from a TV or a computer: the main profile into the main one, the
     * others into the profile of the same name, or a new one while there's room. Settings (and
     * addons, when it has them) become the backup's; the library, watch progress and watched marks
     * are added to what's here ([TvBackupFormat.mergeProgress]). Throws with the message to show
     * when it isn't a backup.
     */
    suspend fun restoreBackup(text: String): RestoreReport {
        val document = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: throw IllegalArgumentException(TvBackupFormat.NOT_A_BACKUP)
        val contents = TvBackupFormat.read(document)
        var report = RestoreReport(unreadable = contents.unreadable)
        val used = mutableSetOf<Int>()
        for (backedUp in contents.profiles) {
            val name = backedUp.name.ifBlank { if (backedUp.isPrimary) profiles.primary.name else "Profile" }
            val free = profiles.profiles.filter { it.id !in used }
            val existing = if (backedUp.isPrimary) free.firstOrNull { it.isPrimary }
            else free.firstOrNull { backedUp.name.isNotBlank() && it.name.trim().equals(backedUp.name, ignoreCase = true) }
            if (existing != null) used += existing.id
            if (existing != null && !DesktopBackup.mayUse(existing, profile, profiles.primary)) {
                report = report.copy(skipped = report.skipped + name)
                continue
            }
            val target = existing ?: profiles.add(
                name, colorHex = backedUp.avatarColorHex ?: profiles.file.nextColor(),
                usesPrimaryAddons = backedUp.usesPrimaryAddons != false, avatarId = backedUp.avatarId
            )
            if (target == null) {
                report = report.copy(skipped = report.skipped + name)
                continue
            }
            used += target.id
            val settingsSaved = restoreInto(target, backedUp)
            report = report.copy(
                restored = if (existing != null) report.restored + name else report.restored,
                added = if (existing == null) report.added + name else report.added,
                needPin = if (backedUp.hadPin && !target.isLocked) report.needPin + name else report.needPin,
                settingsNotSaved = if (settingsSaved) report.settingsNotSaved else report.settingsNotSaved + name
            )
        }
        return report
    }

    /** False when [target]'s settings couldn't go to the Fetch website this computer is paired with. */
    private suspend fun restoreInto(target: DesktopProfile, backedUp: BackupProfile): Boolean {
        val open = target.id == profile.id
        val dir = profileDir(target)
        // Limits first: a kids profile never comes back without them.
        if (!target.isPrimary) {
            val limited = DesktopBackup.withParental(target, backedUp.parental)
            if (limited.kidsRules != target.kidsRules) profiles.update(target.copy(kidsRules = limited.kidsRules))
            if (limited.limits != target.limits) profiles.setLimits(limited, limited.limits)
            profiles.titleLists.setLists(
                target.id,
                DesktopBackup.withTitleLists(profiles.titleLists.listsFor(target.id), backedUp.parental, withAllowed = target.kidsRules == null)
            )
        }
        if (open) {
            storeProgress(TvBackupFormat.mergeProgress(progress, backedUp.progress))
            val items = DesktopBackup.mergeLibrary(library.toList(), backedUp.library)
            library.addAll(items.drop(library.size))
            profileWrites.run { libraryStore.save(LibraryFile(library.toList())) }
        } else {
            progressFile(dir).let { it.save(TvBackupFormat.mergeProgress(it.load(), backedUp.progress)) }
            libraryFile(dir).let { it.save(LibraryFile(DesktopBackup.mergeLibrary(it.load().items, backedUp.library))) }
        }
        // A profile on the main profile's addons has none of its own to restore.
        val addonList = backedUp.addons
        if (addonList != null && (target.isPrimary || !target.usesPrimaryAddons)) {
            val (urls, disabled) = DesktopBackup.addonList(addonList)
            val file = File(addonsDir(target), "addons.json")
            if (addonsDir(target) == addonsDir(profile)) {
                val removed = store.load().toSet() - urls.toSet()
                profileWrites.run { store.save(urls, disabled) }
                pushAddonsToServer(removed)
                reloadAddons()
            } else {
                AddonStore(file).save(urls, disabled)
            }
        }
        val features = backedUp.settings?.takeIf { it.isNotEmpty() } ?: return true
        val shared = com.fetch.desktop.sync.SyncSettingsBlob.sharedSettings(JsonObject(mapOf("features" to features)))
        if (open) {
            // Sent to the website like any change made here.
            val badgesBefore = badges.settings
            updateSettings { shared.applyTo(it) }
            shared.streamBadges?.let(badges::applyRemote)
            if (badges.settings != badgesBefore) queueBadgesPush(badgesBefore)
            return true
        }
        settingsFile(dir).let { file -> file.save(shared.applyTo(file.load().migrated())) }
        shared.streamBadges?.let(StreamBadgesState(scope, File(dir, "stream-badges.json"))::applyRemote)
        val web = websiteSync ?: return true
        // Written whole, or the website's older settings would come back when that profile opens.
        return try {
            settingsBaseMutex.withLock {
                val result = web.pushSharedSettings(target.id, shared) ?: return@withLock false
                settingsBaseScope(result.profileId)?.let {
                    saveSettingsBase(com.fetch.desktop.sync.SharedSettingsBaseStore(File(dir, SETTINGS_BASE_FILE)), it, result.base)
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** The profile whose addons this one uses on the website (profile 1's when shared). */
    private val addonProfileId: Int get() = if (profile.usesPrimaryAddons) DesktopProfile.PRIMARY_ID else profile.id

    /** Orders addon pushes, so an older list can't reach the server after a newer one. */
    private val addonPushLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends the addon list to the server. The list and switches are read when the push runs, under
     * [addonPushLock], so the last push always carries the latest state. [removed] are addons
     * removed here, kept out of the push even when the account has them switched off.
     */
    private fun pushAddonsToServer(removed: Set<String> = emptySet()) {
        // Paired with a Fetch website, the list goes there, as on TV.
        val web = websiteSync ?: return
        // A profile sharing the main profile's addons doesn't push them, as on TV.
        if (!profile.isPrimary && profile.usesPrimaryAddons) return
        // Pending until the website takes it: a failed push is sent again by the next sync.
        website?.markPending(addonsPendingKey)
        scope.launch {
            addonPushLock.withLock { runCatching { sendPendingAddons(web, removed) } }
        }
    }

    /** The website's addon list applied here; see [SyncMerge.addons]. */
    private suspend fun applyAccountAddons(remoteAddons: List<com.fetch.desktop.sync.RemoteAddon>) {
        val localUrls = store.load()
        val localDisabled = store.loadDisabled()
        val addonMerge = SyncMerge.addons(localUrls, remoteAddons, localDisabled = localDisabled)
        val listChanged = addonMerge.local.map(SyncMerge::addonKey) != localUrls.map(SyncMerge::addonKey)
        val switchesChanged = addonMerge.disabled.map(SyncMerge::addonKey).toSet() != localDisabled.map(SyncMerge::addonKey).toSet()
        if (listChanged || switchesChanged) {
            val saved = profileWrites.run {
                runCatching { store.save(addonMerge.local, addonMerge.disabled) }
                    .onFailure { message = "Couldn't save the addon list from your account: ${it.message}" }
                    .isSuccess
            } ?: false
            // When the file couldn't be written, the account's list still applies for this session.
            if (saved) reloadAddons() else reloadAddons(addonMerge.local, addonMerge.disabled)
        }
    }

    /** Tells the Fetch website about profile, PIN and limit changes made here, while paired with one, as on TV. */
    private val profileSync = object : ProfilesState.SyncListener {
        override fun onProfilesChanged(deleted: DesktopProfile?) {
            websiteSync?.let { web ->
                // Pending until the website takes it: a failed push is sent again by the next sync.
                website?.markPending(com.fetch.desktop.website.FetchWebsiteState.PENDING_PROFILES)
                scope.launch {
                    profilePushLock.withLock {
                        runCatching {
                            deleted?.let { web.deleteProfile(it.id) }
                            sendPendingProfiles(web)
                        }
                    }
                }
            }
        }

        override fun onPinChanged(profile: DesktopProfile, pin: String?) {
            websiteSync?.let { web ->
                scope.launch {
                    runCatching {
                        if (!web.setPin(profile.id, pin)) {
                            message = "${profile.name}'s PIN changed here only: the Fetch website wants the old PIN, so change it there too."
                        }
                    }
                }
            }
        }

        override fun onLimitsChanged(profile: DesktopProfile) {
            // The website keeps a profile's limits on the profile itself.
            websiteSync?.let { web ->
                website?.markPending(com.fetch.desktop.website.FetchWebsiteState.PENDING_PROFILES)
                scope.launch { profilePushLock.withLock { runCatching { sendPendingProfiles(web) } } }
            }
        }

        // A profile the website locks is checked there, which also brings its profile token.
        override suspend fun verifyRemotePin(profile: DesktopProfile, pin: String): PinGate.Result? =
            website?.verifyPin(profile.id, pin)
    }

    init {
        profiles.listener = profileSync
    }

    // --- Addons ---

    /** Fetches the saved addons, or [override] and its switched-off ones when the file couldn't take them. */
    private suspend fun reloadAddons(override: List<String>? = null, overrideDisabled: Set<String> = emptySet()) {
        addonsLoading = true
        val urls = override ?: store.load()
        val results = withContext(Dispatchers.IO) {
            urls.map { url ->
                async {
                    url to try {
                        Result.success(client.fetchAddon(url))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        // Read after the fetches, so a switch flipped while they ran isn't undone here.
        val disabled = if (override != null) overrideDisabled else store.loadDisabled()
        addons.clear()
        unreachableAddons.clear()
        results.forEach { (url, result) ->
            result.fold(
                onSuccess = { addons.add(it.copy(enabled = url !in disabled)) },
                onFailure = { unreachableAddons.add(url to (it.message ?: "Unreachable")) }
            )
        }
        addonsLoading = false
        addonsChanged()
    }

    fun refreshAddons() {
        scope.launch { reloadAddons() }
    }

    fun installAddon(input: String) {
        scope.launch {
            val addon = try {
                withContext(Dispatchers.IO) { client.fetchAddon(input) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Couldn't install that addon"
                return@launch
            }
            if (addon.needsConfiguration) {
                openInBrowser(configureUrl(addon))
                message = "${addon.displayName} must be configured first: its page is open in your browser. Install the link it gives you."
                return@launch
            }
            val key = AddonUrls.split(addon.baseUrl).let { (p, q) -> p + q }
            if (addons.any { AddonUrls.split(it.baseUrl).let { (p, q) -> p + q } == key }) {
                message = "${addon.displayName} is already installed"
                return@launch
            }
            // The link from an addon's configure page replaces the addon in place (TV: installOrReplace),
            // keeping its order: one Configure was opened for, or one that can't work until configured.
            val replaced = addons.indexOfFirst { it.id == addon.id && (configuring.remove(it.id) || it.needsConfiguration) }
            if (replaced >= 0) {
                val old = addons[replaced]
                addons[replaced] = addon.copy(enabled = old.enabled)
                rows.removeAll { it.addon.baseUrl == old.baseUrl }
                persist()
                pushAddonsToServer()
                message = "Updated ${addon.displayName}"
                addonsChanged()
                return@launch
            }
            addons.add(addon)
            persist()
            pushAddonsToServer()
            message = "Installed ${addon.displayName}"
            addonsChanged()
        }
    }

    /** The installed addons that are switched on: the ones streams, catalogs, meta and subtitles come from. */
    val activeAddons: List<Addon> get() = addons.filter { it.enabled }

    /** Installed addons switched off, by saved URL; unreachable ones keep what was saved for them. */
    private fun disabledAddonUrls(): Set<String> {
        val unreachableDisabled = store.loadDisabled().filter { url -> unreachableAddons.any { it.first == url } }
        return addons.filter { !it.enabled }.map { it.baseUrl }.toSet() + unreachableDisabled
    }

    /** The TV's per-addon enable switch: a switched-off addon stays installed but is never asked. */
    fun setAddonEnabled(addon: Addon, enabled: Boolean) {
        val index = addons.indexOfFirst { it.baseUrl == addon.baseUrl }
        if (index < 0 || addons[index].enabled == enabled) return
        addons[index] = addons[index].copy(enabled = enabled)
        persist()
        pushAddonsToServer()
        addonsChanged()
    }

    fun removeAddon(addon: Addon) {
        addons.remove(addon)
        persist()
        pushAddonsToServer(removed = setOf(addon.baseUrl))
        rows.removeAll { it.addon.baseUrl == addon.baseUrl }
        askedAddonsChanged()
    }

    /** The addon's own settings page, for addons that say they're configurable. */
    fun configureUrl(addon: Addon): String = com.fetch.tv.core.addon.addonConfigureUrl(addon.baseUrl)

    /** Addons whose configure page is open: the link it sends back replaces them. */
    private val configuring = mutableSetOf<String>()

    fun configureAddon(addon: Addon) {
        configuring += addon.id
        openInBrowser(configureUrl(addon))
        message = "Opened ${addon.displayName}'s settings in your browser. Its Install button sends the new link back to Fetch."
    }

    fun openInBrowser(url: String) {
        val opened = runCatching { ProcessBuilder("xdg-open", url).start(); true }.getOrDefault(false) ||
            runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)); true }.getOrDefault(false)
        if (!opened) message = "Couldn't open a browser. The link is $url"
    }

    fun forgetUnreachable(url: String) {
        unreachableAddons.removeAll { it.first == url }
        persist()
    }

    fun moveAddon(addon: Addon, delta: Int) {
        val from = addons.indexOf(addon)
        val to = from + delta
        if (from < 0 || to !in addons.indices) return
        addons.removeAt(from)
        addons.add(to, addon)
        persist()
        pushAddonsToServer()
        addonsChanged()
    }

    private fun persist() {
        // Unreachable addons stay saved so a network blip at startup doesn't uninstall them.
        val urls = addons.map { it.baseUrl } + unreachableAddons.map { it.first }
        profileWrites.run {
            try {
                store.save(urls, disabledAddonUrls())
            } catch (e: Exception) {
                message = "Couldn't save the addon list: ${e.message}"
            }
        }
    }

    private fun addonsChanged() {
        reloadRows()
        askedAddonsChanged()
    }

    /** Everything but Home's rows that asks the addons. */
    private fun askedAddonsChanged() {
        liveTv.refreshSources()
        discover.setAddons(activeAddons, settings.discoverCatalog)
        tracking.addonsChanged()
        search.sourcesChanged()
    }

    // --- Home ---

    private var visibilityCache: Triple<kotlinx.serialization.json.JsonObject, ProgressFile, com.fetch.desktop.home.TitleVisibility>? = null

    /** The titles this profile's suggestions leave out ("Not interested", "Hide watched titles"). */
    val titleVisibility: com.fetch.desktop.home.TitleVisibility
        get() {
            val hidden = settings.hiddenTitles
            val file = progress
            visibilityCache?.takeIf { it.first === hidden && it.second === file }?.let { return it.third }
            return com.fetch.desktop.home.TitleVisibility(com.fetch.tv.data.hidden.HiddenTitles.read(hidden), file)
                .also { visibilityCache = Triple(hidden, file, it) }
        }

    /** May [preview] be suggested: allowed for this profile, and not a title it isn't interested in. */
    fun suggestible(preview: MetaPreview): Boolean = allowed(preview) && !titleVisibility.isNotInterested(preview)

    /** "Not interested": [preview] stops being suggested, on every device of this profile. */
    fun hideTitle(preview: MetaPreview) = withImdbId(preview) { item ->
        val title = com.fetch.tv.data.hidden.HiddenTitle(
            // Both ids it can come back under: the one it has here, and its IMDb id.
            ids = listOfNotNull(item.id, item.imdbId, preview.id).filter { it.isNotBlank() }.distinct(),
            type = item.apiType, name = item.name, poster = item.poster, hiddenAt = System.currentTimeMillis()
        )
        updateSettings { it.copy(hiddenTitles = com.fetch.tv.data.hidden.HiddenTitles.hide(it.hiddenTitles, title)) }
        messageWithAction(tr("“%1\$s” won’t be suggested again. Restore it in Settings", item.name), tr("Undo")) { restoreTitle(title) }
    }

    fun restoreTitle(title: com.fetch.tv.data.hidden.HiddenTitle) =
        updateSettings { it.copy(hiddenTitles = com.fetch.tv.data.hidden.HiddenTitles.restore(it.hiddenTitles, title)) }

    fun setHideWatched(hide: Boolean) =
        updateSettings { it.copy(hiddenTitles = com.fetch.tv.data.hidden.HiddenTitles.withHideWatched(it.hiddenTitles, hide)) }

    /** The catalogs Home shows in their order, minus disabled ones. Pins, folders and built-in rows are placed by HomeLayout. */
    val homeRows: List<CatalogRow>
        get() {
            val visible = rows.filter { !com.fetch.desktop.addons.HomeCatalogOrder.isDisabled(settings, it.ordered) }
            // The catalog order (synced with the TV), then the rest in addon order. "Follow addons
            // order" keeps addon order.
            val ordered = if (settings.layout.followAddonsOrder) visible
            else com.fetch.desktop.addons.HomeCatalogOrder.ordered(visible, settings) { it.ordered.tvKey }
            // A rating limit hides what it rules out, as on TV, and so does "Hide unreleased".
            val hideUnreleased = settings.hideUnreleased
            val visibility = titleVisibility
            if (limits.maxRating == null && kidsRules?.approvedTitlesOnly != true && titleLists.hidden.isEmpty() && !hideUnreleased && !visibility.filtersHome) return ordered
            return ordered.map { row -> row.copy(items = row.items.filter { allowed(it) && !(hideUnreleased && isUnreleased(it)) && visibility.onHome(it) }) }
                // "Approved titles only" empties most catalogs: the approved titles have rows of their own.
                .filter { kidsRules?.approvedTitlesOnly != true || it.items.isNotEmpty() }
        }

    /** Pins the Home row [tvKey] (a catalog's TV key, a collection's or a built-in row's) to the top, or lets it go. */
    fun setRowPinned(tvKey: String, pinned: Boolean) =
        updateSettings { com.fetch.desktop.addons.HomeCatalogOrder.setPinned(it, tvKey, pinned) }

    /** Shows the catalog [tvKey] as a Top 10 chart, or as a plain row. */
    fun setCatalogChart(tvKey: String, chart: Boolean) = updateSettings { s ->
        s.copy(chartCatalogs = if (chart) (s.chartCatalogs - tvKey) + tvKey else s.chartCatalogs - tvKey)
    }

    fun setCatalogEnabled(key: String, enabled: Boolean) = updateSettings { s ->
        val row = rows.firstOrNull { it.key == key }
        if (row != null) return@updateSettings com.fetch.desktop.addons.HomeCatalogOrder.setEnabled(s, row.ordered, enabled)
        s.copy(disabledCatalogs = if (enabled) s.disabledCatalogs - key else (s.disabledCatalogs - key) + key)
    }

    // --- Home catalog order and its sync (the TV's HomeCatalogSettingsSyncService) ---

    private var homeCatalogPush: Job? = null

    /** Home's addon catalogs (not filter rows), as the TV's catalog sync names them. */
    val syncableCatalogs: List<com.fetch.desktop.addons.SyncableCatalog>
        get() = rows.filter { it.filter == null }.map { com.fetch.desktop.addons.SyncableCatalog(it.key, it.addon.id, it.catalog.apiType, it.catalog.id) }

    /**
     * A change to Home's catalogs here goes to the Fetch website's Home layout half a second later,
     * as on TV. It stays pending until the website takes it: a failed push is sent again by the
     * next sync, and a pull meanwhile doesn't put the website's older layout back (#1523).
     */
    private fun pushHomeCatalogs() {
        val web = websiteSync ?: return
        website?.markPending(homePendingKey)
        homeCatalogPush?.cancel()
        homeCatalogPush = scope.launch {
            delay(500)
            homePushLock.withLock { runCatching { sendPendingHomeLayout(web) } }
        }
    }

    private val homePendingKey: String get() = com.fetch.desktop.website.FetchWebsiteState.pendingKey(com.fetch.desktop.website.FetchWebsiteState.PENDING_HOME, profile.id)

    /** One Home layout write at a time, and none in the middle of the sync's pull. */
    private val homePushLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends Home's layout when a change here hasn't reached the website, merged with a newer one
     * there (#1522), which a sync then brings here. False when nothing could be written (a
     * locked profile); throws when the website can't be reached. Either way it stays pending.
     */
    private suspend fun sendPendingHomeLayout(web: com.fetch.desktop.website.FetchWebsiteSync): Boolean {
        val website = website ?: return true
        val revision = website.pendingRevision(homePendingKey) ?: return true
        if (addonsLoading) return false
        val payload = com.fetch.desktop.addons.HomeCatalogSync.payload(syncableCatalogs, settings, websiteHome, collections.collections.map { it.id })
        val pushed = web.pushHomeLayout(profile.id, payload, installedAddonIds()) ?: return false
        websiteHome = payload
        website.clearPending(homePendingKey, revision)
        if (pushed == com.fetch.desktop.website.WebsitePush.MERGED) syncAfterMerge()
        return true
    }

    private fun reloadRows() {
        val wanted = activeAddons.flatMap { addon ->
            addon.catalogs
                // Catalogs that need an extra (search, genre) can't be shown as a plain row.
                .filter { catalog -> catalog.extra.none { it.isRequired } && catalog.extraRequired.isEmpty() }
                .map { CatalogRow(addon, it) } +
                // Filter rows over this addon's catalogs follow them, as on TV.
                filterRows.mapNotNull { row ->
                    val source = row.source as? FilterRowSource.AddonCatalog ?: return@mapNotNull null
                    if (source.addonId != addon.id) return@mapNotNull null
                    addon.catalogs.firstOrNull { it.id == source.catalogId && it.apiType == source.type }?.let { CatalogRow(addon, it, filter = row) }
                }
        }
        rows.clear()
        rows.addAll(wanted)
        updateSettings { com.fetch.desktop.addons.HomeCatalogOrder.withSyncedPins(it, wanted.map(CatalogRow::ordered)) }
        val generation = ++rowsGeneration
        wanted.forEach { row ->
            scope.launch {
                val updated = try {
                    row.copy(items = withContext(Dispatchers.IO) { client.catalog(row.addon, row.catalog, extra = row.extra) }, loading = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    row.copy(loading = false, error = e.message ?: "Couldn't load")
                }
                // A newer reload replaced these rows; its own request fills them.
                if (generation != rowsGeneration) return@launch
                val index = rows.indexOfFirst { it.key == row.key }
                if (index >= 0) rows[index] = updated
            }
        }
    }

    private var rowsGeneration = 0

    // --- Links (fetch://, stremio://) ---

    /**
     * Opens a link as the TV's MainActivity does: a title's page, a search, or an addon to
     * install (not on a restricted profile). Parsed by the TV's own parser, so a link opens the
     * same on both.
     */
    fun openDeepLink(url: String) {
        when (val link = com.fetch.tv.core.deeplink.DeepLinkParser.parse(url)) {
            is com.fetch.tv.domain.deeplink.AppDeepLink.Meta -> navigate(
                Screen.Detail(
                    MetaPreview(
                        id = link.id, type = ContentType.fromString(link.type), name = "", poster = null,
                        posterShape = com.fetch.tv.domain.model.PosterShape.POSTER, background = null, logo = null,
                        description = null, releaseInfo = null, imdbRating = null, genres = emptyList(),
                        imdbId = link.id.takeIf { it.startsWith("tt") }
                    )
                )
            )
            is com.fetch.tv.domain.deeplink.AppDeepLink.Search -> {
                openSection(Screen.Search)
                search.search(link.query)
            }
            is com.fetch.tv.domain.deeplink.AppDeepLink.AddonInstall -> if (limits.isRestricted) {
                message = "Addons can't be installed on ${profile.name}"
            } else {
                openSection(Screen.Settings(SettingsPage.ADDONS))
                message = "Installing the addon…"
                installAddon(com.fetch.tv.core.addon.normalizeAddonInstallUrl(link.manifestUrl) ?: link.manifestUrl)
            }
            null -> message = "Fetch can't open that link"
        }
    }

    // --- Filter rows ---

    private val filterRowsStore = filterRowsFile(profileDir(profile))

    /** Home rows built from filters (Settings › Content & Discovery › Filter rows). */
    var filterRows: List<FilterRow> by mutableStateOf(filterRowsStore.load().rows)
        private set

    /** A filter row over a media server library, as Home shows it. */
    data class ServerFilterRowView(val row: FilterRow, val items: List<MetaPreview> = emptyList(), val loading: Boolean = true, val error: String? = null)

    val serverFilterRows = mutableStateListOf<ServerFilterRowView>()

    fun saveFilterRow(row: FilterRow) {
        val updated = if (filterRows.any { it.id == row.id }) filterRows.map { if (it.id == row.id) row else it } else filterRows + row
        storeFilterRows(updated)
    }

    fun deleteFilterRow(id: String) = storeFilterRows(filterRows.filterNot { it.id == id })

    private fun storeFilterRows(rows: List<FilterRow>) {
        filterRows = rows
        profileWrites.run {
            runCatching { filterRowsStore.save(FilterRowsFile(rows)) }.onFailure { message = "Couldn't save filter rows: ${it.message}" }
        }
        reloadRows()
        refreshServerFilterRows()
    }

    /** Loads each server filter row's first page from its server. */
    fun refreshServerFilterRows() {
        val wanted = filterRows.filter { r ->
            val s = r.source as? FilterRowSource.ServerLibrary ?: return@filter false
            servers.enabled.any { a -> a.id == s.accountId && a.libraries.any { it.id == s.libraryId } }
        }
        serverFilterRows.clear()
        serverFilterRows.addAll(wanted.map { ServerFilterRowView(it) })
        wanted.forEach { row ->
            val source = row.source as FilterRowSource.ServerLibrary
            scope.launch {
                val view = try {
                    val page = servers.filtered(source.accountId, source.libraryId, row.filters, 0, FILTER_ROW_PAGE)
                    ServerFilterRowView(row, page?.items.orEmpty(), loading = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ServerFilterRowView(row, loading = false, error = e.message ?: "Couldn't load")
                }
                val i = serverFilterRows.indexOfFirst { it.row.id == row.id }
                if (i >= 0) serverFilterRows[i] = view
            }
        }
    }

    // --- Continue Watching ---

    private val continueWatchingRows: Pair<List<ProgressEntry>, List<ProgressEntry>>
        get() = WatchHistory.continueWatchingRows(
            com.fetch.desktop.tracking.withinWindow(
                com.fetch.desktop.parental.visibleProgress(progress, titleLists),
                settings.tracking.continueWatchingDays, System.currentTimeMillis()
            ).let { file ->
                val dismissals = nextUpDismissals
                val today = LocalDate.now().toKotlinLocalDate()
                file.copy(entries = file.entries.filterNot { NextUpHiding.hides(dismissals, it, today) })
            },
            LocalDate.now().toKotlinLocalDate(), settings.showUnairedNextUp, settings.continueWatchingSort
        )

    /** Continue Watching, by Layout › Continue Watching's settings. */
    val continueWatching: List<ProgressEntry> get() = continueWatchingRows.first

    /** Unaired Next Up episodes, soonest first, with "Separate Upcoming row". */
    val upcoming: List<ProgressEntry> get() = continueWatchingRows.second

    fun isUpcoming(entry: ProgressEntry): Boolean = WatchHistory.isUpcoming(entry, LocalDate.now().toKotlinLocalDate())

    // --- New episodes for caught-up shows ---

    private val airingChecked = mutableMapOf<String, Long>()

    /**
     * Re-reads the episode lists of caught-up shows and Next Up shows, at most every
     * [AIRING_RECHECK_MS] each, so a show comes back to Continue Watching when a new episode is
     * listed and the Upcoming dates stay right, as the TV's Continue Watching refresh does.
     */
    private suspend fun refreshAiring(force: Set<String> = emptySet()) {
        val now = System.currentTimeMillis()
        val shows = (progress.caughtUp.map { Triple(it.contentId, it.contentType, it.name) } +
            progress.entries.filter { it.upNext && it.contentType != "movie" }.map { Triple(it.contentId, it.contentType, it.name) })
            .distinctBy { it.first }
            .filter { (id, _, _) -> !ServerItemRef.isServerId(id) && (id in force || now - (airingChecked[id] ?: 0L) >= AIRING_RECHECK_MS) }
        for ((id, type, name) in shows) {
            // A lookup that fails (or finds nothing, as before the addons have loaded) isn't
            // counted as a check, so the next refresh (the one after loading the addons) retries.
            val meta = runCatching { withContext(Dispatchers.IO) { client.meta(activeAddons, type, id) } }.getOrNull() ?: continue
            airingChecked[id] = now
            if (meta.videos.isEmpty()) continue
            val known = progress.entries.firstOrNull { it.contentId == id }
            val caught = progress.caughtUp.firstOrNull { it.contentId == id }
            val target = PlaybackTarget(
                contentId = id,
                contentType = type,
                name = meta.name.ifBlank { name },
                poster = known?.poster ?: caught?.poster ?: meta.poster,
                backdrop = known?.backdrop ?: caught?.backdrop ?: meta.background,
                logo = known?.logo ?: caught?.logo ?: meta.logo,
                video = null,
                episodes = meta.videos
            )
            storeProgress(WatchHistory.refreshShow(progress, target, System.currentTimeMillis(), fromFurthest = settings.nextUpFromFurthest))
        }
        returnUndismissed()
    }

    /** The saved position for this title, when it is in progress or has a next episode waiting. */
    fun progressFor(contentId: String): ProgressEntry? =
        progress.entries.firstOrNull { it.contentId == contentId && !it.hidden }

    fun resumeEntry(videoId: String): ProgressEntry? =
        progress.entries.firstOrNull { it.videoId == videoId && !it.upNext && WatchHistory.resumeStart(progress, videoId) != null }

    fun openContinueWatching(entry: ProgressEntry, play: Boolean) {
        // An episode that hasn't aired can't play yet: its show's page opens instead.
        navigate(Screen.Detail(entry.toPreview(), autoPlay = play && !isUpcoming(entry), videoId = entry.videoId))
    }

    // --- Shows hidden from Next Up (synced; watch-sync.md) ---

    /** Shows removed from Continue Watching whose Next Up stays hidden, on every device of this profile. */
    val nextUpDismissals: com.fetch.tv.data.local.NextUpDismissals
        get() = com.fetch.tv.data.local.NextUpDismissals.fromStored(settings.nextUpDismissals.values.toSet())

    private fun clearNextUpDismissal(contentId: String) {
        val id = contentId.trim()
        if (id in settings.nextUpDismissals) updateSettings { it.copy(nextUpDismissals = it.nextUpDismissals - id, nextUpDismissedHere = it.nextUpDismissedHere - contentId) }
    }

    /** Settings › Layout › Hidden from Up Next: brings a show's Next Up back, here and on the profile's other devices. */
    fun restoreNextUp(contentId: String) {
        updateSettings { it.copy(nextUpDismissals = it.nextUpDismissals - contentId.trim()) }
        returnUndismissed()
    }

    /** Next Up cards removed here come back once their dismissal is gone or no longer holds (the episode aired). */
    private fun returnUndismissed() {
        val back = NextUpHiding.returning(settings.nextUpDismissedHere, progress, nextUpDismissals, LocalDate.now().toKotlinLocalDate())
        if (back.isEmpty()) return
        storeProgress(back.fold(progress) { held, id -> WatchHistory.unhideNextUp(held, id) })
        updateSettings { it.copy(nextUpDismissedHere = it.nextUpDismissedHere - back) }
    }

    fun removeFromContinueWatching(entry: ProgressEntry) {
        // Warnings from the saves below share the snackbar with Undo, which would replace them.
        message = null
        // The synced dismissal keeps the show's Next Up off the profile's other devices too.
        NextUpHiding.dismissalOf(entry, LocalDate.now().toKotlinLocalDate(), System.currentTimeMillis())?.let { dismissal ->
            updateSettings {
                it.copy(
                    nextUpDismissals = it.nextUpDismissals + (dismissal.contentId.trim() to dismissal.encode()),
                    nextUpDismissedHere = it.nextUpDismissedHere + entry.contentId
                )
            }
        }
        val before = progress.entries.filter { it.contentId == entry.contentId }
        storeProgress(WatchHistory.hide(progress, entry.contentId, System.currentTimeMillis()))
        // The website's and every connected tracker's resume points go too, as on TV, so the next
        // sync doesn't bring the title back; they wait out the Undo first.
        val saveWarning = message
        message = null
        val removals = tracking.forgetPositions(entry.contentId, entry.contentType, CW_REMOVAL_UNDO_MS)
        val removedAt = System.currentTimeMillis()
        val removed = listOfNotNull("Removed ${entry.name} from Continue Watching", saveWarning, message).joinToString(". ")
        messageWithAction(removed, "Undo") {
            // Too late once the trackers have been told: the title is gone there.
            if (System.currentTimeMillis() - removedAt >= CW_REMOVAL_UNDO_MS) return@messageWithAction
            tracking.keepPositions(removals)
            clearNextUpDismissal(entry.contentId)
            storeProgress(WatchHistory.unhide(progress, entry.contentId, before))
        }
        // The button goes when its time is up.
        val action = messageAction
        scope.launch {
            delay(CW_REMOVAL_UNDO_MS)
            if (messageAction === action && action != null) {
                messageAction = null
                message = null
            }
        }
    }

    fun startFromBeginning(entry: ProgressEntry) {
        startOver(entry.contentId)
        navigate(Screen.Detail(entry.toPreview(), autoPlay = true, videoId = entry.videoId))
    }

    /** Detail's "Start over": forget where this title was stopped and play it from the top. */
    fun startOverDetail() {
        val current = sources ?: return
        startOver(current.preview.id)
        playBest()
    }

    /** Clears [contentId]'s position here. */
    private fun startOver(contentId: String) {
        storeProgress(WatchHistory.clearPosition(progress, contentId))
    }

    // --- Watched state ---

    fun isWatched(videoId: String): Boolean = videoId in watchedSet

    private var watchedCache: Pair<List<String>, Set<String>> = emptyList<String>() to emptySet()
    private val watchedSet: Set<String>
        get() {
            val list = progress.watched
            if (watchedCache.first !== list) watchedCache = list to list.toSet()
            return watchedCache.second
        }

    /**
     * Marks [videos] of [preview] (or the movie itself when empty) watched or unwatched here, on
     * Trakt and Simkl, as the TV's "Mark as watched" does.
     */
    fun setWatched(
        preview: MetaPreview,
        videos: List<Video>,
        watched: Boolean,
        episodes: List<Video> = detailMeta?.takeIf { it.id == preview.id }?.videos.orEmpty(),
        /** Tells the trackers even when it's already so here, as the Calendar (which shows the website's marks) needs. */
        resend: Boolean = false,
        /** "Mark as watched on…": when, instead of now. Only used for marking watched. */
        whenWatched: com.fetch.tv.core.util.WatchedWhen? = null
    ) {
        val base = PlaybackTarget(
            contentId = preview.id,
            contentType = preview.apiType,
            name = preview.name,
            poster = preview.poster,
            backdrop = preview.backdropUrl,
            logo = preview.logo,
            video = null,
            episodes = episodes
        )
        val targets = if (videos.isEmpty()) listOf(base) else videos.map { base.copy(video = it) }
        val ids = targets.map { it.videoId }
        val changed = if (resend) ids else ids.filter { (it in watchedSet) != watched }
        if (changed.isEmpty()) return
        val now = System.currentTimeMillis()
        storeProgress(WatchHistory.setWatched(progress, base, ids, watched, now))
        if (watched) clearNextUpDismissal(preview.id)
        // Each one at its own time where that is its release date: an episode's own air date
        // (never the series' premiere — an undated episode falls back to now), or the film's,
        // from the open detail page or else the preview, as the menu that offered it read it.
        val movieReleased = detailMeta?.takeIf { it.id == preview.id }?.released ?: preview.released
        targets.filter { it.videoId in changed }.forEach { target ->
            val time = whenWatched?.takeIf { watched }?.let { choice ->
                WatchTime(
                    atMs = com.fetch.tv.core.util.watchedAtFor(
                        choice,
                        target.video.let { video -> if (video != null) video.released else movieReleased },
                        now
                    ),
                    dateUnknown = choice == com.fetch.tv.core.util.WatchedWhen.Unknown
                )
            }
            tracking.setWatched(target, watched, time)
        }
        // Your media servers' copies say played too, as on TV.
        servers.mirrorWatched(preview.apiType, targets.map { it.videoId }.filter { it in changed }, watched)
        message = when {
            videos.size > 1 -> "Marked ${videos.size} episodes ${if (watched) "watched" else "unwatched"}"
            videos.size == 1 -> "Marked ${episodeTag(videos[0].season, videos[0].episode) ?: "episode"} ${if (watched) "watched" else "unwatched"}"
            else -> "Marked ${preview.name} ${if (watched) "watched" else "unwatched"}"
        }
    }

    /** A server title's played marks are its server's: opening it takes them here, without sending them back. */
    private fun takeServerPlayedState(preview: MetaPreview) {
        scope.launch {
            val states = servers.playedStates(preview.id) ?: return@launch
            val played = states.filterValues { it }.keys.filter { it !in watchedSet }
            val unplayed = states.filterValues { !it }.keys.filter { it in watchedSet }
            if (played.isEmpty() && unplayed.isEmpty()) return@launch
            storeProgress(progress.copy(watched = progress.watched.filter { it !in unplayed } + played))
        }
    }

    /** Whether a whole title counts as watched: the movie, or every aired episode of a series. */
    fun isTitleWatched(preview: MetaPreview, episodes: List<Video>): Boolean {
        if (preview.type != ContentType.SERIES) return isWatched(preview.id)
        val real = episodes.filter { (it.season ?: 0) > 0 }
        return real.isNotEmpty() && real.all { isWatched(it.id) }
    }

    /** From a poster's menu: a movie directly, a series by every episode (fetched first). */
    fun setTitleWatched(preview: MetaPreview, watched: Boolean) {
        if (preview.type != ContentType.SERIES) {
            setWatched(preview, emptyList(), watched)
            return
        }
        scope.launch {
            val meta = runCatching { withContext(Dispatchers.IO) { client.meta(activeAddons, preview.rawType, preview.id) } }.getOrNull()
            val episodes = meta?.videos.orEmpty().filter { (it.season ?: 0) > 0 && isAired(it) }
            if (episodes.isEmpty()) {
                message = "Couldn't load ${preview.name}'s episodes"
                return@launch
            }
            setWatched(preview, episodes, watched, meta?.videos.orEmpty())
        }
    }

    /** The Calendar's and Watch statistics' data. */
    val insights = com.fetch.desktop.insights.InsightsState(this, scope)

    /** Marks a calendar entry watched, or not. False when no addon lists its episode. */
    suspend fun setCalendarWatched(entry: com.fetch.tv.data.website.api.WebsiteCalendarEntry, watched: Boolean): Boolean {
        val type = if (entry.isMovie) "movie" else "series"
        val meta = runCatching { withContext(Dispatchers.IO) { client.meta(activeAddons, type, entry.seriesImdbId) } }.getOrNull()
        val preview = com.fetch.desktop.data.LibraryEntry(id = entry.seriesImdbId, type = type, name = entry.seriesName, poster = entry.poster, addedAt = 0).toPreview()
        val videos = if (entry.isMovie) {
            emptyList()
        } else {
            listOf(meta?.videos.orEmpty().firstOrNull { it.season == entry.season && it.episode == entry.episode } ?: return false)
        }
        setWatched(preview, videos, watched, meta?.videos.orEmpty(), resend = true)
        return true
    }

    /**
     * Saves [file] as is: in memory now, on disk from the IO pool (playback saves every few
     * seconds, which shouldn't hold up the UI thread). Writes that pile up collapse into the newest.
     */
    private fun storeProgress(file: ProgressFile) {
        val queued = profileWrites.queuePending(file) {
            scope.launch(Dispatchers.IO) { writePendingProgress() }
        }
        if (queued) progress = file
    }

    /** Writes the newest pending progress, one write at a time and in order (also on shutdown). */
    private fun writePendingProgress() = profileWrites.drainPending { file ->
        try {
            progressStore.save(file)
        } catch (_: Exception) {
            // Losing one position update isn't worth interrupting playback for.
        }
    }

    // --- Library ---

    fun isInLibrary(id: String): Boolean = library.any { it.id == id }

    /** Adds to or removes from the local library only (Manage lists); Trakt and Simkl are left alone. */
    fun setInLocalLibrary(preview: MetaPreview, on: Boolean) {
        if (on == isInLibrary(preview.id)) return
        if (on) library.add(LibraryEntry.from(preview, addedAt = System.currentTimeMillis())) else library.removeAll { it.id == preview.id }
        profileWrites.run {
            runCatching { libraryStore.save(LibraryFile(library.toList())) }.onFailure { message = "Couldn't save the library: ${it.message}" }
        }
    }

    fun toggleLibrary(preview: MetaPreview, meta: Meta? = null) {
        if (isInLibrary(preview.id)) {
            library.removeAll { it.id == preview.id }
            tracking.setWatchlisted(preview, on = false)
            message = "Removed from library"
        } else {
            val enriched = if (meta == null) preview else preview.copy(
                name = meta.name,
                poster = meta.poster ?: preview.poster,
                background = meta.background ?: preview.background,
                logo = meta.logo ?: preview.logo,
                description = meta.description ?: preview.description,
                releaseInfo = meta.releaseInfo ?: preview.releaseInfo,
                imdbRating = meta.imdbRating ?: preview.imdbRating,
                genres = meta.genres.ifEmpty { preview.genres }
            )
            library.add(LibraryEntry.from(enriched, addedAt = System.currentTimeMillis()))
            tracking.setWatchlisted(enriched, on = true)
            message = if (tracking.connected.isEmpty()) "Added to library"
            else "Added to library and ${tracking.connected.joinToString(" and ") { it.watchlistName }}"
        }
        profileWrites.run {
            try {
                libraryStore.save(LibraryFile(library.toList()))
            } catch (e: Exception) {
                message = "Couldn't save the library: ${e.message}"
            }
        }
    }

    // --- Search ---

    /** Catalogs that can answer a search: they take a "search" extra and need nothing else. */
    private fun searchableRows(): List<CatalogRow> = activeAddons.flatMap { addon ->
        addon.catalogs
            .filter { catalog ->
                catalog.supportsExtra("search") &&
                    catalog.extra.none { it.isRequired && !it.name.equals("search", ignoreCase = true) } &&
                    catalog.extraRequired.none { !it.equals("search", ignoreCase = true) }
            }
            .map { CatalogRow(addon, it) }
    }

    /** Everything a search asks: the addon catalogs above, then the libraries of the media servers signed in to. */
    private fun searchSources(): List<SearchSource> =
        searchableRows().map { row ->
            SearchSource.addon(row.addon, row.catalog) { query -> withContext(Dispatchers.IO) { client.search(row.addon, row.catalog, query) } }
        } + servers.enabled.flatMap { account ->
            account.libraries.filter { it.selected && (it.type == "movie" || it.type == "series") }.map { lib ->
                SearchSource.server(account.id, servers.label(account), lib.id, lib.name, lib.type) { query -> servers.search(account.id, lib.id, query) }
            }
        }

    /** The Search page: its merged results, people and filters. */
    val search = SearchState(
        scope,
        sources = ::searchSources,
        askPeople = { query -> tmdb.searchPeople(query) },
        libraryIds = ::savedTitleKeys,
        shown = ::suggestible
    )

    /** The keys of every title in the library and on the lists of connected services, for Search's "In my library". */
    private fun savedTitleKeys(): Set<String> = libraryIdSet(
        lists.providers.flatMap { lists.lists(it) }.flatMap { it.items }
            .map { LibraryIds(it.id, if (it.type.equals("movie", ignoreCase = true)) "movie" else it.type) }
    )

    /** Saves the current query in Recent searches (on Enter, or opening a result), newest first. */
    fun rememberSearch(query: String = search.query) {
        val q = query.trim()
        if (q.length < 2) return
        updateSettings { s -> s.copy(recentSearches = (listOf(q) + s.recentSearches.filterNot { it.equals(q, ignoreCase = true) }).take(MAX_RECENT_SEARCHES)) }
    }

    fun removeRecentSearch(query: String) = updateSettings { s -> s.copy(recentSearches = s.recentSearches - query) }

    fun clearRecentSearches() = updateSettings { it.copy(recentSearches = emptyList()) }

    // --- Detail and sources ---

    private fun loadDetail(requested: MetaPreview, videoId: String?) {
        detailMeta = null
        sources = null
        sourcesJob?.cancel()
        detailLoading = true
        scope.launch {
            // A title from TMDB (More like this, a person's page) opens by its IMDb id when TMDB
            // knows one, so it comes from your addons like any other.
            var preview = requested
            val tmdbOnly = TmdbClient.parseTmdbId(requested.id)
            if (tmdbOnly != null) {
                val imdb = runCatching { tmdb.client.imdbId(tmdbOnly, requested.type == ContentType.SERIES) }.getOrNull()
                if (imdb != null) {
                    preview = requested.copy(id = imdb, imdbId = imdb)
                    val current = screen
                    if (current is Screen.Detail && current.preview.id == requested.id) screen = current.copy(preview = preview)
                }
            }
            val isServer = ServerItemRef.isServerId(preview.id)
            // No addon knows it: your media servers may.
            suspend fun fromServers(type: String) = preview.id.takeIf { it.startsWith("tt") }?.let { servers.detailsByImdb(it, type, preview.name) }
            var meta = when {
                // A title only on your media server comes from the server, not the addons.
                isServer -> servers.details(preview.id)
                TmdbClient.parseTmdbId(preview.id) != null -> tmdb.metaFor(tmdbOnly!!, preview.type == ContentType.SERIES)
                else -> withContext(Dispatchers.IO) {
                    client.meta(com.fetch.desktop.home.metaAddonOrder(activeAddons, preview, settings.layout.preferExternalMeta), preview.rawType, preview.id)
                    // A series can't be played without its episodes. A movie can: its details come after its sources.
                } ?: if (preview.type == ContentType.SERIES) fromServers("series") else null
            }
            val current = screen
            if (current is Screen.Detail && current.preview.id == preview.id) {
                detailMeta = meta
                detailLoading = false
                if (isServer) takeServerPlayedState(preview)
                // Look up sources straight away so the Play button can name what it will start:
                // the movie, or for a series the episode asked for, the one in Continue Watching,
                // or the first.
                val videos = meta?.videos.orEmpty()
                val first = firstEpisode(videos)
                val isSeries = preview.type == ContentType.SERIES || first != null
                val wantedId = videoId ?: progressFor(preview.id)?.videoId
                val episode = videos.firstOrNull { it.id == wantedId } ?: first
                when {
                    !isSeries -> offerSources(preview)
                    episode != null -> offerSources(preview, episode)
                }
                if (meta == null && !isSeries && !isServer && TmdbClient.parseTmdbId(preview.id) == null) {
                    meta = fromServers("movie")
                    if (meta != null && detailMeta == null && (screen as? Screen.Detail)?.preview?.id == preview.id) detailMeta = meta
                }
                // TMDB's details arrive after the addon's, so the page and sources don't wait.
                if (meta != null && !isServer && TmdbClient.parseTmdbId(meta.id) == null) {
                    val enriched = tmdb.enrich(meta, isSeries)
                    if (enriched !== meta && detailMeta === meta && (screen as? Screen.Detail)?.preview?.id == preview.id) {
                        detailMeta = enriched
                        // The episode being offered gets TMDB's title and artwork too.
                        sources?.video?.let { v -> enriched.videos.firstOrNull { it.id == v.id } }?.let { v -> sources = sources?.copy(video = v) }
                    }
                }
            }
        }
    }

    fun loadSources(preview: MetaPreview, video: Video? = null) {
        val videoId = video?.id ?: preview.id
        val tag = video?.let { episodeTag(it.season, it.episode) }
        val label = video?.let { v -> listOfNotNull(tag, v.title.takeIf { it.isNotBlank() }).joinToString(" · ") }
            ?.let { "${preview.name} · $it" }
            ?: preview.name
        sourcesJob?.cancel()
        val serverItem = ServerItemRef.isServerId(videoId)
        val asked = if (serverItem) emptyList() else client.streamAddons(activeAddons, preview.rawType, videoId)
        sources = SourcesState(
            preview = preview, video = video, videoId = videoId, label = label, episodeTag = tag,
            addons = com.fetch.desktop.playback.FetchProgress.start(asked.map { it.displayName })
        )
        // Play pressed before the sources: the last link that worked, or the fetching panel's wait.
        if (autoPlayPending && !reuseLastLink()) startAutoPlayWait()
        sourcesJob = scope.launch {
            // Addons and your own servers are asked at once; each answer is ranked in as it comes
            // (the TV's fetching panel), and the ranker puts your copies first.
            var own = emptyList<Stream>()
            val results = mutableListOf<com.fetch.tv.data.remote.addon.AddonStreamResult>()
            suspend fun publish(done: Boolean) {
                val streams = own + results.flatMap { it.streams }
                val ranked = rank(streams)
                val current = sources?.takeIf { it.videoId == videoId } ?: return
                var progress = current.addons
                if (done) progress = com.fetch.desktop.playback.FetchProgress.finished(progress)
                sources = current.copy(
                    loading = !done,
                    streams = streams,
                    ranked = ranked,
                    failedAddons = results.filter { it.error != null }.map { "${it.addon.displayName}: ${it.error}" },
                    addons = progress
                )
                checkAutoPlay()
            }
            if (serverItem) {
                own = servers.streamsForItem(videoId)
            } else coroutineScope {
                launch {
                    own = servers.streams(preview.rawType, videoId, preview.name, yearOf(preview.releaseInfo))
                    if (own.isNotEmpty()) publish(done = false)
                }
                client.streamsAsAnswered(activeAddons, preview.rawType, videoId, timeoutMs = addonRequestTimeoutMs).collect { result ->
                    results += result
                    sources?.takeIf { it.videoId == videoId }?.let { s ->
                        sources = s.copy(addons = com.fetch.desktop.playback.FetchProgress.answered(s.addons, result))
                    }
                    publish(done = false)
                }
            }
            publish(done = true)
            // What Best match picked, for Ready tonight and the Home hero's spec line.
            sources?.takeIf { it.videoId == videoId }?.let { homeExtras.saveBestMatch(preview.apiType, videoId, it.best) }
        }
    }

    /** A title page's sources: asked for now, or left for Play when "Show the pick on the Play button" is off. */
    private fun offerSources(preview: MetaPreview, video: Video? = null) {
        if (settings.autoPlay.bestMatchPreview || autoPlayPending) return loadSources(preview, video)
        sourcesJob?.cancel()
        val tag = video?.let { episodeTag(it.season, it.episode) }
        val label = video?.let { v -> listOfNotNull(tag, v.title.takeIf { it.isNotBlank() }).joinToString(" · ") }?.let { "${preview.name} · $it" } ?: preview.name
        sources = SourcesState(preview, video, video?.id ?: preview.id, label, tag, loading = false, idle = true)
    }

    /** How long one addon's request may take (Settings › Stream Selection › Stream selection timeout). */
    private val addonRequestTimeoutMs: Long get() = com.fetch.desktop.data.AutoPlaySettings.requestTimeoutMs(settings.addonTimeoutSeconds)

    // --- Auto-play: the fetching panel's wait (the TV's direct auto-play) ---

    private val linkCache = com.fetch.desktop.playback.StreamLinkCache(profileDir(profile))
    private var autoPlayTimer: Job? = null
    private var autoPlayWaitOver = false

    /** The binge group to look for first, when Reuse Binge Group remembers one for this show. */
    private fun rememberedBingeGroup(contentId: String): com.fetch.desktop.playback.BingeHint? {
        val ap = settings.autoPlay
        return if (ap.reuseBingeGroup && ap.preferBingeGroup) linkCache.bingeGroup(contentId) else null
    }

    /** Starts waiting for the addons as the TV does: Instant, a few seconds, or Unlimited (every addon). */
    private fun startAutoPlayWait() {
        val current = sources ?: return
        if (settings.autoPlayMode == AutoPlayMode.MANUAL && rememberedBingeGroup(current.preview.id) == null) {
            // "Pick every time": the sources open and fill in as the addons answer.
            stopAutoPlayWait()
            sourcesPanelOpen = true
            return
        }
        val wait = settings.addonTimeoutSeconds
        autoPlayTimer?.cancel()
        autoPlayWaitOver = wait == 0
        extras.autoPlayWaiting = true
        extras.autoPlayDeadlineMs = if (com.fetch.desktop.data.AutoPlaySettings.isBoundedTimeout(wait)) System.currentTimeMillis() + wait * 1000L else null
        if (com.fetch.desktop.data.AutoPlaySettings.isBoundedTimeout(wait)) {
            autoPlayTimer = scope.launch {
                delay(wait * 1000L)
                autoPlayWaitOver = true
                extras.autoPlayDeadlineMs = null
                checkAutoPlay()
            }
        }
        checkAutoPlay()
    }

    private fun stopAutoPlayWait() {
        autoPlayPending = false
        autoPlayTimer?.cancel()
        autoPlayWaitOver = false
        extras.autoPlayWaiting = false
        extras.autoPlayDeadlineMs = null
    }

    /** Runs auto-play's rules on the sources in so far; see [com.fetch.desktop.playback.AutoPlayPicker.decide]. */
    private fun checkAutoPlay() {
        if (!autoPlayPending) return
        val current = sources ?: return
        if (current.idle) return
        val ap = settings.autoPlay
        // With allowed addons chosen, their answers are all auto-play waits for (the TV's sourcesNeededForPick).
        val needed = com.fetch.desktop.playback.AutoPlayPicker.addonsNeededForPick(current.addons.map { it.name }, ap.allowedAddons)
        val neededAnswered = needed != null && needed.all { name ->
            current.addons.any { it.name == name && it.status != com.fetch.desktop.playback.AddonFetchStatus.LOADING }
        }
        val decision = com.fetch.desktop.playback.AutoPlayPicker.decide(
            ranked = current.ranked,
            mode = settings.autoPlayMode,
            regex = settings.autoPlayRegex,
            rules = settings.rankingRules,
            startEarly = ap.startEarly,
            bingeHint = rememberedBingeGroup(current.preview.id),
            next = current.video?.let { it.season to (it.episode ?: 0) },
            anyAnswered = current.ranked.isNotEmpty() || current.addons.any { it.status != com.fetch.desktop.playback.AddonFetchStatus.LOADING },
            allAnswered = !current.loading || neededAnswered,
            waitOver = autoPlayWaitOver,
            installedAddonNames = installedAddonNames,
            allowedAddons = ap.allowedAddons
        )
        when (decision) {
            is com.fetch.desktop.playback.AutoPlayDecision.Play -> {
                stopAutoPlayWait()
                play(decision.pick, manual = false)
            }
            com.fetch.desktop.playback.AutoPlayDecision.ShowSources -> {
                stopAutoPlayWait()
                sourcesPanelOpen = true
                message = if (current.ranked.isEmpty() && !current.loading) "No sources found" else "No source to play automatically. Pick one below."
            }
            com.fetch.desktop.playback.AutoPlayDecision.Wait -> Unit
        }
    }

    /** The fetching panel's "Play now": the best so far, without waiting for the rest. */
    fun playBestSoFar() {
        val pick = sources?.best ?: return
        stopAutoPlayWait()
        play(pick, manual = false)
    }

    /** The fetching panel's "See all sources". */
    fun showAllSourcesNow() {
        stopAutoPlayWait()
        sourcesPanelOpen = true
    }

    /**
     * The link "Reuse Last Link" would play for [videoId]: fresh enough, and not from an addon that
     * is switched off now. An addon that is merely missing (its manifest failed to load) doesn't
     * rule it out. Home asks this too, so Resume stays on offer when only this link can play.
     */
    fun reusableLink(videoId: String): com.fetch.desktop.playback.CachedLink? {
        val ap = settings.autoPlay
        if (!ap.reuseLastLink || ServerItemRef.isServerId(videoId)) return null
        val link = linkCache.validLink(videoId, ap.reuseLastLinkCacheHours) ?: return null
        if (activeAddons.none { it.displayName == link.addonName } && addons.any { !it.enabled && it.displayName == link.addonName }) return null
        return link
    }

    /** "Reuse Last Link": plays the link that last worked for these sources' video, if it's fresh enough. */
    private fun reuseLastLink(): Boolean {
        val current = sources ?: return false
        val link = reusableLink(current.videoId) ?: return false
        stopAutoPlayWait()
        // Replayed, it keeps the age it had: reusing it doesn't restart its expiry.
        playStream(link.toStream(), builtIn = null, reusedSavedAtMs = link.savedAtMs)
        return true
    }

    /**
     * The source Play starts, by Settings › Stream Selection › Play: the best match, the first
     * playable source in addon order, or the first matching a pattern. Null for "Pick every time"
     * or when nothing qualifies.
     */
    fun pickAuto(ranked: List<RankedStream>, mode: AutoPlayMode = settings.autoPlayMode): RankedStream? =
        pickSource(com.fetch.desktop.playback.AutoPlayPicker.allowed(ranked, installedAddonNames, settings.autoPlay.allowedAddons), mode, settings.autoPlayRegex)

    /** The installed addons' names, as their sources carry them (for "Allowed addons for autoplay"). */
    val installedAddonNames: Set<String> get() = addons.mapTo(linkedSetOf()) { it.displayName }

    /** A rule from a source's menu ("Prefer addon", "Never this release group"), saved to Stream Selection. */
    fun applyRankingRule(change: (StreamRankingRules) -> StreamRankingRules, confirmation: String) {
        updateSettings { it.copy(rankingRules = change(it.rankingRules)) }
        message = confirmation
    }

    fun releaseGroupOf(stream: Stream): String? =
        if (stream.serverTarget == null) StreamTitleParser.parse(stream).releaseGroup else null

    private suspend fun rank(streams: List<Stream>): List<RankedStream> = withContext(Dispatchers.Default) {
        StreamRanker.rank(streams, rules = settings.rankingRules, isPlayable = ExternalPlayer::canPlay)
    }

    private fun rerankSources() {
        val current = sources ?: return
        if (current.loading) return
        scope.launch {
            val ranked = rank(current.streams)
            if (sources?.videoId == current.videoId) sources = current.copy(ranked = ranked)
        }
    }

    /** Plays the best match now, or as soon as the sources are in. */
    fun playBest() {
        val current = sources ?: return
        if (current.idle) {
            // Not asked yet ("Show the pick on the Play button" is off): ask now, then play.
            autoPlayPending = true
            loadSources(current.preview, current.video)
            return
        }
        if (current.loading) {
            if (autoPlayPending) return
            autoPlayPending = true
            if (!reuseLastLink()) startAutoPlayWait()
            return
        }
        if (reuseLastLink()) return
        val remembered = rememberedBingeGroup(current.preview.id)
            ?.let { com.fetch.desktop.playback.AutoPlayPicker.bingeMatch(current.ranked, it, null, current.video?.let { v -> v.season to (v.episode ?: 0) }) }
        val pick = remembered ?: pickAuto(current.ranked)
        if (pick != null) play(pick, manual = false) else sourcesPanelOpen = true
    }

    /** Plays a trailer in the built-in player when it's the Default Player, else in mpv's window. */
    fun playTrailer(ytId: String, title: String) = trailers.play(ytId, title)

    private val trailers by lazy { com.fetch.desktop.trailer.TrailerPlayer(scope, youtube.host) }

    /** Plays [ranked] for the title or episode the sources are for, resuming where it was left. */
    fun play(ranked: RankedStream, builtIn: Boolean? = null, manual: Boolean = true) {
        val context = sources ?: return
        // Picked by hand over Best match's choice: offer "Prefer this next time" once it plays.
        if (manual) {
            com.fetch.tv.core.streams.ranking.PreferNextTime.recordManualPick(
                ranked.stream,
                context.streams.filter(ExternalPlayer::canPlay),
                settings.rankingRules,
                com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities.Permissive
            )
        }
        playStream(ranked.stream, builtIn)
    }

    /** Plays [stream] for the title or episode the sources are for. */
    private fun playStream(stream: Stream, builtIn: Boolean?, reusedSavedAtMs: Long? = null) {
        stopAutoPlayWait()
        autoplayRun = 0
        val context = sources ?: return
        val meta = detailMeta?.takeIf { it.id == context.preview.id }
        if (!allowed(meta, context.preview)) {
            message = "Not available on ${profile.name}"
            return
        }
        val target = PlaybackTarget(
            contentId = context.preview.id,
            contentType = context.preview.apiType,
            name = meta?.name ?: context.preview.name,
            poster = meta?.poster ?: context.preview.poster,
            backdrop = meta?.background ?: context.preview.background,
            logo = meta?.logo ?: context.preview.logo,
            video = context.video,
            episodes = meta?.videos.orEmpty()
        )
        launchPlayback(stream, context.label, target, builtIn = builtIn, alternatives = context.ranked, reusedSavedAtMs = reusedSavedAtMs)
    }

    /**
     * A stream as it starts for [videoId], for Reuse Last Link: [played] saves it once the first
     * position comes in ([reusedSavedAtMs]: the cached link it was replayed from keeps its age),
     * [failed] forgets it when it never opened. The file is written off the UI thread.
     */
    private inner class PlayedLink(val videoId: String, val stream: Stream, val reusedSavedAtMs: Long?) {
        fun played() {
            scope.launch(Dispatchers.IO) { linkCache.saveLink(videoId, stream, reusedSavedAtMs) }
        }

        fun failed() {
            // Only this link: one that played since (another source) is kept.
            val url = stream.getStreamUrl() ?: return
            scope.launch(Dispatchers.IO) { linkCache.forgetLink(videoId, url) }
        }
    }

    /** The stream playing (or last played), for the next episode's binge group. */
    private var playingStream: Stream? = null

    /**
     * Bookkeeping as [stream] starts for [target]: the binge group remembers it, the queue lets go
     * of it, and "Prefer this next time" is offered if it was picked by hand. Reuse Last Link
     * remembers it only once it really plays ([PlayedLink]).
     */
    private fun startedPlaying(stream: Stream, target: PlaybackTarget) {
        playingStream = stream
        if (stream.serverTarget == null) linkCache.saveBingeGroup(target.contentId, stream)
        extras.markStarted(target.videoId)
        extras.clearPostPlay(exceptVideoId = target.videoId)
        extras.offerPreferNextTime()
    }

    /**
     * Starts mpv with the player settings and any addon subtitles, resuming from the saved
     * position, then follows it for Continue Watching and Up Next.
     */
    private fun launchPlayback(
        stream: Stream,
        label: String,
        target: PlaybackTarget,
        start: String? = null,
        builtIn: Boolean? = null,
        alternatives: List<RankedStream> = emptyList(),
        /** Set when [stream] is Reuse Last Link's cached link: when that was saved. */
        reusedSavedAtMs: Long? = null
    ): Boolean {
        // A channel opened from a title page, or tried again: nothing to resume, track or finish.
        if (target.video == null && liveTv.repository.isLiveChannel(target.contentType, target.videoId)) {
            val channel = playerSession?.channel?.takeIf { it.videoId == target.videoId } ?: liveTv.lineup?.channels?.firstOrNull { it.videoId == target.videoId }
                ?: com.fetch.tv.domain.livetv.LiveChannel("", target.videoId, target.contentType, target.name, logo = target.logo ?: target.poster)
            playChannel(channel, picked = stream, builtIn = builtIn)
            return true
        }
        // False when a screen-time limit refuses it; true once it's on its way (or the player is asked).
        currentBlock()?.let {
            screenTimeBlock = it
            return false
        }
        // "Ask every time": the built-in player or mpv's window, unless one is already open.
        if (builtIn == null && settings.player.askPlayer && playerSession == null && LibMpv.available) {
            playerChoice = { choice ->
                playerChoice = null
                if (choice != null) launchPlayback(stream, label, target, start, choice, alternatives, reusedSavedAtMs)
            }
            return true
        }
        startedPlaying(stream, target)
        val link = PlayedLink(target.videoId, stream, reusedSavedAtMs)
        // One launch at a time: a newer one (a second click, the next source, a source switch)
        // replaces one still getting ready, rather than both opening a player (#754).
        launchJob?.cancel()
        launchJob = scope.launch {
            val player = settings.player
            val serverStream = servers.serverStream(stream)
            // Fetch's own position first; otherwise where the server says you stopped.
            val resume = start ?: WatchHistory.resumeStart(progress, target.videoId)
                ?: serverStream?.resumePositionMs?.takeIf { it > 60_000 }?.let { (it / 1000).toString() }
            // The server's own subtitle files, then the addons' in your language. The addons and
            // the skip segments are asked at once, and the built-in player doesn't wait for them:
            // it opens now and takes them as they arrive (#754).
            val serverSubtitles = if (player.subtitleMode == SubtitleMode.OFF) {
                emptyList()
            } else {
                serverStream?.subtitles.orEmpty().map { it.url }
            }
            val addonSubtitlesLater = if (player.subtitleMode != SubtitleMode.OFF && player.forwardAddonSubtitles &&
                !ServerItemRef.isServerId(target.contentId)
            ) {
                async { lookupOrEmpty { addonSubtitles(target, player.subtitleLanguage ?: Locale.getDefault().language) } }
            } else {
                null
            }
            // The built-in player also offers a Skip button for segments that aren't automatic.
            val segmentsLater = if (player.builtInPlayer || player.autoSkip.isNotEmpty()) async { lookupOrEmpty { segmentsFor(target) } } else null
            // Media server quality: a capped bitrate plays the server's transcode instead of the file.
            val played = serverStream?.let { servers.transcodeUrl(it, player.serverMaxBitrateKbps) }
                ?.let { stream.copy(url = it) } ?: stream
            // The window is closing: nothing new starts (an Up Next still looking up its source).
            if (closing) return@launch
            val useBuiltIn = builtIn ?: (player.builtInPlayer || playerSession != null)
            if (useBuiltIn && LibMpv.available &&
                playEmbedded(
                    stream, played, label, target, resume, MpvArgs.build(player, serverSubtitles), serverStream,
                    segmentsLater, addonSubtitlesLater, alternatives, link
                )
            ) {
                return@launch
            }
            // Without mpv there's nothing to play the link in: say how to get it, and offer the link,
            // rather than wait for subtitles or hand a debrid link to the browser.
            // (A YouTube page still opens in the browser.)
            val playedUrl = ExternalPlayer.playableUrl(played)
            if (playedUrl != null && !ExternalPlayer.isYouTubePage(playedUrl) && ExternalPlayer.findMpv() == null) {
                addonSubtitlesLater?.cancel()
                segmentsLater?.cancel()
                reportMissingMpv(playedUrl)
                return@launch
            }
            // mpv's window takes its subtitles on the command line, so it waits for them, and says so.
            if (addonSubtitlesLater?.isCompleted == false || segmentsLater?.isCompleted == false) {
                message = "Getting subtitles and skip times ready…"
            }
            val subtitles = serverSubtitles + addonSubtitlesLater?.await().orEmpty()
            val options = MpvArgs.build(player, subtitles)
            val segments = segmentsLater?.await().orEmpty()
            if (closing) return@launch
            val skipper = SkipPlanner(segments, player.autoSkip).takeUnless { it.isEmpty }
            closePlayer()
            when (val result = ExternalPlayer.play(played, label, start = resume, options = options)) {
                is ExternalPlayer.Result.Started -> {
                    message = if (resume != null) "Resuming in ${result.player}" else "Opening in ${result.player}"
                    rememberForSpeedTest(played, target)
                    followProgress(result, target, serverStream, skipper, segments, link)
                }
                is ExternalPlayer.Result.Failed -> {
                    val missing = result.link
                    if (missing != null) {
                        // Not the link's fault: it stays saved.
                        reportMissingMpv(missing)
                    } else {
                        message = result.message
                        link.failed()
                    }
                }
            }
        }
        return true
    }

    // --- Live TV ---

    private val liveStreams = com.fetch.tv.core.livetv.LiveStreamMemory()

    /**
     * Plays [channel]; Channel up and down step through [among]. [picked] is a source chosen by
     * hand. Watching a channel isn't watching a title: nothing is resumed, scrobbled or kept in
     * Continue Watching, and nothing follows it. Screen time counts.
     */
    fun playChannel(
        channel: com.fetch.tv.domain.livetv.LiveChannel,
        among: List<com.fetch.tv.domain.livetv.LiveChannel>? = null,
        picked: Stream? = null,
        builtIn: Boolean? = null
    ) {
        currentBlock()?.let {
            screenTimeBlock = it
            return
        }
        if (builtIn == null && settings.player.askPlayer && playerSession == null && LibMpv.available) {
            playerChoice = { choice ->
                playerChoice = null
                if (choice != null) playChannel(channel, among, picked, choice)
            }
            return
        }
        liveTv.tuned(channel, among)
        launchJob?.cancel()
        launchJob = scope.launch {
            val useBuiltIn = LibMpv.available && (builtIn ?: (settings.player.builtInPlayer || playerSession != null))
            val session = if (useBuiltIn) obtainPlayerSession() else null
            if (closing) return@launch
            val opened = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerStream>()
            try {
                if (session != null) tuneIn(session, channel, picked, opened) else openChannelWindow(channel, picked, opened)
            } finally {
                // A server keeps a tuner for each stream it opened, played or not, until told.
                opened.forEach { stream -> servers.report(stream, positionMs = 0, finished = false)?.let { endingWork += it } }
            }
        }
    }

    /** The sidebar's Live TV: the guide, playing the last channel over it when that's chosen. */
    fun openLiveTv() {
        val opening = screen != Screen.LiveTv
        openSection(Screen.LiveTv)
        if (!opening || settings.layout.liveTv.startOnLastChannel != true || playerSession != null) return
        val last = liveTv.device.lastChannel?.channel ?: return
        if (liveTv.sources.any { it.key == last.sourceKey }) playChannel(last)
    }

    /** Plays a media server's recording, as any file of its own. */
    fun playRecording(recording: com.fetch.desktop.livetv.LiveRecording) {
        scope.launch {
            val stream = servers.streamsForItem(recording.videoId).firstOrNull(ExternalPlayer::canPlay)
            if (stream == null) {
                message = tr("No source is playing %1\$s right now.", recording.recording.name)
                return@launch
            }
            launchPlayback(
                stream, recording.recording.name,
                PlaybackTarget(
                    contentId = recording.videoId, contentType = "movie", name = recording.recording.name,
                    poster = recording.recording.image, backdrop = null, logo = null, video = null
                )
            )
        }
    }

    /** The next or the previous channel of the ones [playChannel] was given. */
    fun stepChannel(delta: Int) {
        val lineup = liveTv.lineup ?: return
        lineup.step(delta)?.takeIf { it.key != lineup.currentKey }?.let { playChannel(it, builtIn = true) }
    }

    /** Back to the channel watched before this one. */
    fun lastChannel() {
        liveTv.lineup?.previous?.let { playChannel(it, builtIn = true) }
    }

    /** [channel]'s streams as its sources answer: its own server, or the addons and servers. */
    private fun channelStreams(channel: com.fetch.tv.domain.livetv.LiveChannel, opened: MutableSet<ServerStream>): kotlinx.coroutines.flow.Flow<List<Stream>> =
        kotlinx.coroutines.flow.flow {
            if (ServerItemRef.isServerId(channel.videoId)) {
                emit(servers.streamsForItem(channel.videoId).onEach { stream -> servers.serverStream(stream)?.let { opened += it } })
            } else {
                client.streamsAsAnswered(activeAddons, channel.type, channel.videoId, timeoutMs = addonRequestTimeoutMs).collect { emit(it.streams) }
            }
        }

    private fun rememberedStream(channel: com.fetch.tv.domain.livetv.LiveChannel): Stream? = linkCache.validLink(
        com.fetch.tv.core.livetv.LiveStreamMemory.cacheKey(channel.type, channel.videoId),
        (com.fetch.tv.core.livetv.LiveStreamMemory.MAX_AGE_MS / 3_600_000).toInt()
    )?.toStream()

    /** Remembers the stream that shows a picture on [channel], to try first next time. */
    private fun rememberStream(channel: com.fetch.tv.domain.livetv.LiveChannel, stream: Stream) {
        val url = stream.getStreamUrl() ?: return
        if (stream.serverTarget != null || !com.fetch.tv.core.livetv.LiveStreamMemory.canRemember(url)) return
        scope.launch(Dispatchers.IO) {
            linkCache.saveLink(com.fetch.tv.core.livetv.LiveStreamMemory.cacheKey(channel.type, channel.videoId), stream)
        }
    }

    /** Plays [channel] in the built-in player until it is left, or nothing is left to try. */
    private suspend fun tuneIn(session: PlayerSession, channel: com.fetch.tv.domain.livetv.LiveChannel, picked: Stream?, opened: MutableSet<ServerStream>) {
        val sameChannel = session.channel?.key == channel.key
        session.title = channel.name
        session.channel = channel
        session.target = channelTarget(channel)
        session.segments = emptyList()
        if (!sameChannel) session.sources = emptyList()
        session.addonSubtitles = emptyList()
        session.nextEpisode = null
        session.resumedFromSec = null
        session.description = channel.description
        session.cast = emptyList()
        session.upNextAt = null
        session.creditsOfLoad = null
        session.tuning = true
        val options = MpvArgs.build(settings.player, emptyList())
        val tuner = com.fetch.desktop.livetv.LiveTuner(
            memory = liveStreams,
            play = { stream, timeout -> playLiveStream(session, channel, stream, options, timeout) },
            urlOf = ExternalPlayer::playableUrl,
            onRememberedFailed = { stream ->
                val url = stream.getStreamUrl()
                scope.launch(Dispatchers.IO) {
                    linkCache.forgetLink(com.fetch.tv.core.livetv.LiveStreamMemory.cacheKey(channel.type, channel.videoId), url)
                }
            }
        )
        tuner.run(picked, rememberedStream(channel), channelStreams(channel, opened))
        if (playerSession !== session || session.channel?.key != channel.key) return
        session.tuning = false
        if (session.mpv.failure == null) {
            session.mpv.fail(com.fetch.desktop.player.PlaybackFailure.of(com.fetch.desktop.player.PlaybackErrorKind.NEVER_STARTED))
        }
    }

    private fun channelTarget(channel: com.fetch.tv.domain.livetv.LiveChannel) =
        PlaybackTarget(contentId = channel.videoId, contentType = channel.type, name = channel.name, poster = channel.logo, backdrop = null, logo = null, video = null)

    /** One try at [stream] for [channel]: ends when the file does, never starts in time, or stops loading. */
    private suspend fun playLiveStream(
        session: PlayerSession,
        channel: com.fetch.tv.domain.livetv.LiveChannel,
        stream: Stream,
        options: List<String>,
        startTimeoutMs: Long
    ): com.fetch.desktop.livetv.LiveTuner.Played = coroutineScope {
        val url = ExternalPlayer.playableUrl(stream) ?: return@coroutineScope com.fetch.desktop.livetv.LiveTuner.Played(started = false, playedMs = 0)
        val mpv = session.mpv
        session.stream = stream
        session.tuning = true
        val load = ++session.loads
        reportRefusedMpvOptions(mpv.load(url, channel.name, null, options, stream.behaviorHints?.proxyHeaders?.request.orEmpty()))
        val serverStream = servers.serverStream(stream)
        val loadedAt = System.currentTimeMillis()
        var startedAt = 0L
        session.watchdog.reset(loadedAt)
        val watcher = launch {
            var ticks = 0
            while (session.loads == load) {
                delay(LIVE_POLL_MS)
                val nowMs = System.currentTimeMillis()
                if (mpv.playbackStarted && startedAt == 0L) {
                    startedAt = nowMs
                    session.tuning = false
                    rememberStream(channel, stream)
                    serverStream?.let { servers.reportPlaying(it, 0, com.fetch.tv.data.mediaserver.client.ServerPlayEvent.START) }
                }
                if (startedAt == 0L && nowMs - loadedAt >= startTimeoutMs) mpv.stop()
                val verdict = session.watchdog.step(
                    com.fetch.desktop.player.PlaybackWatchdog.Sample(
                        nowMs, started = mpv.playbackStarted, pausedForCache = mpv.pausedForCache, userPaused = mpv.paused,
                        cacheSec = mpv.property("demuxer-cache-time")?.toDoubleOrNull()
                    )
                )
                if (verdict != com.fetch.desktop.player.PlaybackWatchdog.Verdict.OK) mpv.stop()
                if (startedAt != 0L && !mpv.paused && !mpv.pausedForCache && ++ticks % LIVE_TICKS_PER_SAVE == 0) {
                    countWatched(LIVE_POLL_MS * LIVE_TICKS_PER_SAVE)
                    serverStream?.let { servers.reportPlaying(it, nowMs - startedAt, com.fetch.tv.data.mediaserver.client.ServerPlayEvent.PROGRESS) }
                }
            }
        }
        playbackFollowers++
        try {
            mpv.follow { }
        } finally {
            playbackFollowers--
            watcher.cancel()
        }
        // It dropped: what follows is another try, not an error to show.
        session.tuning = true
        com.fetch.desktop.livetv.LiveTuner.Played(
            started = startedAt != 0L || mpv.playbackStarted,
            playedMs = if (startedAt == 0L) 0 else System.currentTimeMillis() - startedAt
        )
    }

    /** Plays [channel] in mpv's own window: the last stream, or the first that can play. */
    private suspend fun openChannelWindow(channel: com.fetch.tv.domain.livetv.LiveChannel, picked: Stream?, opened: MutableSet<ServerStream>) {
        message = tr("Loading %1\$s…", channel.name)
        val stream = (picked ?: rememberedStream(channel))?.takeIf(ExternalPlayer::canPlay) ?: channelStreams(channel, opened)
            .transformWhile { streams ->
                val playable = streams.firstOrNull(ExternalPlayer::canPlay)
                if (playable != null) emit(playable)
                playable == null
            }.firstOrNull()
        if (stream == null) {
            message = tr("No source is playing %1\$s right now.", channel.name)
            return
        }
        when (val result = ExternalPlayer.play(stream, channel.name, start = null, options = MpvArgs.build(settings.player, emptyList()))) {
            is ExternalPlayer.Result.Failed -> result.link?.let(::reportMissingMpv) ?: run { message = result.message }
            is ExternalPlayer.Result.Started -> {
                message = "Opening in ${result.player}"
                val process = result.process ?: return
                externalPlayers += process
                playbackFollowers++
                val openedAt = System.currentTimeMillis()
                var counted = 0L
                try {
                    while (process.isAlive) {
                        delay(10_000)
                        val played = System.currentTimeMillis() - openedAt
                        if (counted == 0L && process.isAlive) rememberStream(channel, stream)
                        countWatched(played - counted)
                        counted = played
                    }
                } finally {
                    externalPlayers -= process
                    playbackFollowers--
                }
            }
        }
    }

    /** The launch getting a stream ready to play; replaced by the next one (#754). */
    private var launchJob: Job? = null

    /** A lookup that runs beside the launch: a failure is nothing found, not a failed launch. */
    private suspend fun <T> lookupOrEmpty(lookup: suspend () -> List<T>): List<T> = try {
        lookup()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    /** Up to three addon subtitles in [language], best first as the addons sent them. */
    private suspend fun addonSubtitles(target: PlaybackTarget, language: String): List<String> {
        val wanted = MpvArgs.languageCodes(language).split(',').toSet()
        return withContext(Dispatchers.IO) {
            client.subtitles(activeAddons, target.contentType, target.videoId, timeoutMs = 4_000)
        }.filter { (lang, _) -> lang in wanted }.map { it.second }.distinct().take(3)
    }

    /** Intro, recap and credits times for [target] from IntroDB, AniSkip and Anime-Skip; empty when unknown. */
    private suspend fun segmentsFor(target: PlaybackTarget): List<Segment> {
        val video = target.video
        return withTimeoutOrNull(6_000) {
            skipSources.segments(target.contentId, video?.id, video?.season, video?.episode, isMovie = target.contentType == "movie")
        }.orEmpty()
    }

    private val skipSources by lazy { com.fetch.desktop.skip.defaultSkipSources { settings.player } }

    // --- Skip markers: IntroDB submitting and AniSkip "wrong marker" reports, as on TV ---

    /** Where a marker recorded on [target] goes on IntroDB; null when it has no IMDb id there. */
    suspend fun markerTargetFor(target: PlaybackTarget): com.fetch.desktop.skip.MarkerTarget? {
        val video = target.video
        return withTimeoutOrNull(6_000) {
            skipSources.markerTarget(target.contentId, video?.id, video?.season, video?.episode, isMovie = target.contentType == "movie")
        }
    }

    /**
     * The player's Mark button: the first press records where the intro (a movie's credits)
     * starts, the next sends start-to-here to IntroDB with your API key.
     */
    fun markSkipSegment(session: PlayerSession) {
        val apiKey = settings.player.introDbApiKey?.takeIf { it.isNotBlank() } ?: return
        val target = session.target ?: return
        val marker = session.extras.markerTarget ?: return
        val mpv = session.mpv
        when (val press = com.fetch.desktop.skip.SkipMarkerRules.press(session.extras.markerStartSec, mpv.position)) {
            is com.fetch.desktop.skip.SkipMarkerRules.Press.Start -> {
                session.extras.markerStartSec = press.atSec
                mpv.showText(tr("Start marked. Press again where it ends."))
            }
            is com.fetch.desktop.skip.SkipMarkerRules.Press.Submit -> {
                val type = com.fetch.desktop.skip.SkipMarkerRules.markedType(marker.isMovie)
                scope.launch {
                    val ok = skipSources.submitMarker(apiKey, target.contentId, marker, type, press.startSec, press.endSec)
                    // A failed send keeps the start, so pressing Mark again retries without re-marking it.
                    if (ok && session.extras.markerStartSec == press.startSec) session.extras.markerStartSec = null
                    mpv.showText(if (ok) "Marker sent to IntroDB" else "Couldn't send the marker to IntroDB. Press Mark again to retry.")
                }
            }
        }
    }

    /** Reports the Skip button's [segment] as wrong to AniSkip, and stops offering it. */
    fun reportSkipSegment(session: PlayerSession, segment: Segment) {
        if (!com.fetch.desktop.skip.SkipMarkerRules.canReport(segment)) return
        session.segments = session.segments - segment
        // The finish point of this file follows at once, even if it's switched before the next position.
        session.creditsOfLoad?.takeIf { it.first == session.loads }?.second?.set(creditsStartMs(session.segments))
        scope.launch {
            val ok = skipSources.reportWrong(segment)
            session.mpv.showText(if (ok) "Reported the wrong marker. Thanks!" else "Couldn't report the marker")
        }
    }

    private fun followProgress(
        result: ExternalPlayer.Result.Started,
        target: PlaybackTarget,
        serverStream: ServerStream? = null,
        skipper: SkipPlanner? = null,
        segments: List<Segment> = emptyList(),
        link: PlayedLink? = null
    ) {
        val process = result.process ?: return
        val socket = result.ipcSocket ?: return
        externalPlayers += process
        upNextCancelledFor = null
        // Up Next at the threshold, preloading and the queue, in mpv's window too (over IPC).
        val next = target.video?.takeIf { settings.player.autoplayNextEpisode }
            ?.let { WatchHistory.nextEpisode(target.episodes, it, progress.watched.toSet()) }?.takeIf { isAired(it) }
        val upNext = com.fetch.desktop.playback.MpvWindowUpNext(
            settings = { settings.autoPlay },
            segments = segments,
            nextLabel = next?.let { v -> listOfNotNull(episodeTag(v.season, v.episode), v.title.takeIf { it.isNotBlank() }).joinToString(" · ") },
            timeoutSeconds = { settings.addonTimeoutSeconds },
            upcoming = { extras.upcoming(target.videoId).map { item -> listOfNotNull(item.name, item.subtitle).joinToString(" · ") } },
            onPreload = { if (next != null) scope.launch { preloadEpisode(target, next) } },
            onCancelled = { scope.launch { upNextCancelledFor = target.videoId } }
        )
        val credits = creditsStartMs(segments)
        // Media keys and the desktop's "now playing" for mpv's window, over its socket (#762).
        val mpris = com.fetch.desktop.player.mpris.ExternalMpris(target, target.name)
        follow(
            target, serverStream, { skipper }, link,
            creditsStartMs = { credits },
            movedOn = { upNext.movedOn },
            afterEnd = { _, continued ->
                // The countdown ran out and closed the window: the next episode, as at the end of the file.
                if (upNext.movedOn && !continued && upNextCancelledFor != target.videoId) target.video?.let { continueToNext(target, it, countdown = false) }
            }
        ) { onPosition, onSample ->
            try {
                MpvProgress.followToEnd(
                    socket, process,
                    onPosition = onPosition,
                    startup = upNext.startup(),
                    onTimes = { position, duration -> mpris.times(position, duration); upNext.onTimes(position, duration) },
                    onClientMessage = upNext::onClientMessage,
                    onCommands = mpris::connected,
                    onPause = mpris::paused,
                    onLevel = mpris::level,
                    onSample = onSample
                )
            } finally {
                externalPlayers -= process
                mpris.close()
            }
        }
    }

    /**
     * Follows playback, in mpv's window or the built-in player ([run]): saves the position for
     * Continue Watching and screen time, skips segments, scrobbles, tells the media server, and
     * at the end runs Up Next and syncs.
     */
    private fun follow(
        target: PlaybackTarget,
        serverStream: ServerStream?,
        /** Read at each position, so segments that arrive after the start are skipped too (#754). */
        skipper: () -> SkipPlanner?,
        /** The link for Reuse Last Link: saved at the first position, forgotten if it never played. */
        link: PlayedLink? = null,
        /** Where the credits start, when known: reaching them counts as finished (#758). */
        creditsStartMs: () -> Long? = { null },
        /** Up Next moved on from this file to the next episode: it counts as finished (#758). */
        movedOn: () -> Boolean = { false },
        afterEnd: suspend (ending: MpvProgress.Ending, continued: Boolean) -> Unit = { _, _ -> },
        run: suspend (onPosition: (Double) -> MpvProgress.Seek?, onSample: (MpvProgress.Sample) -> Unit) -> MpvProgress.Ending
    ) {
        scope.launch {
            playbackFollowers++
            var scrobbled = false
            var linkSaved = false
            var lastPosition: Double? = null
            var toldServerAt = 0L
            val ending = withContext(Dispatchers.IO) {
                run(
                    { position -> skipper()?.at(position)?.let { MpvProgress.Seek(it.targetSec, "Skipped ${it.displayLabel}") } }
                ) { sample ->
                    scope.launch {
                        // Screen time counts what actually played, not seeks.
                        lastPosition?.let { previous ->
                            val played = sample.positionSec - previous
                            if (played in 0.0..30.0) countWatched((played * 1000).toLong())
                        }
                        lastPosition = sample.positionSec
                        // The media server lists this computer as playing it, and keeps the position.
                        val sampledAt = System.currentTimeMillis()
                        if (serverStream != null && sampledAt - toldServerAt >= SERVER_REPORT_MS) {
                            val event = if (toldServerAt == 0L) com.fetch.tv.data.mediaserver.client.ServerPlayEvent.START
                            else com.fetch.tv.data.mediaserver.client.ServerPlayEvent.PROGRESS
                            toldServerAt = sampledAt
                            servers.reportPlaying(serverStream, (sample.positionSec * 1000).toLong(), event)
                        }
                        // It plays: now it's the link Reuse Last Link replays.
                        if (!linkSaved) {
                            linkSaved = true
                            link?.played()
                        }
                        recordProgress(target, sample, creditsStartMs(), movedOn())
                        // A movie's recommendation is looked up before its end (mpv's window too).
                        if (target.video == null && com.fetch.desktop.playback.PostPlayTiming.shouldPrefetch(sample.positionSec, sample.durationSec, emptyList(), settings.autoPlay)) {
                            extras.prefetchPostPlay(target)
                        }
                        // Trakt and Simkl hear about it once it has really started.
                        if (!scrobbled) {
                            scrobbled = true
                            tracking.scrobble(target, ScrobbleAction.START, sample.percent())
                        }
                    }
                }
            }
            // Never got going (a dead link, an error, closed while it wouldn't load): not reused again.
            if (link != null && ending.last == null && !ending.reachedEnd) link.failed()
            // Stop at 80% or more marks it watched on both services. Finished in the credits, or
            // when Up Next moved on, is sent as watched too (#758).
            val last = ending.last
            val finished = last != null && isFinished(last, creditsStartMs(), movedOn())
            // Up Next moved on after the last position was saved (mpv's window closes at the end of
            // its countdown): saved again, now as finished.
            if (last != null && movedOn() && target.videoId !in progress.watched) recordProgress(target, last, creditsStartMs(), true)
            if (last != null && scrobbled) endingWork += tracking.scrobble(target, ScrobbleAction.STOP, if (finished) 100f else last.percent())
            // And the media server it came from hears where you stopped, or that you finished.
            if (serverStream != null && last != null) {
                servers.report(
                    serverStream,
                    positionMs = (last.positionSec * 1000).toLong(),
                    finished = finished
                )?.let { endingWork += it }
            }
            playbackFollowers--
            // Closing the window: nothing plays next; the sync below still runs.
            if (!closing) {
                val continued = playbackEnded(target, ending)
                afterEnd(ending, continued)
            }
            syncAccount()
        }
    }

    /** Set once the window is closing: playback that ends now moves on to nothing. */
    private var closing = false

    /** Scrobbles and server reports sent as playback ended, so closing can wait for them. */
    private val endingWork = mutableListOf<Job>()
        get() = field.apply { removeAll { it.isCompleted } }

    /** mpv windows being followed; they close with Fetch so where they stopped is recorded. */
    private val externalPlayers = java.util.Collections.synchronizedSet(mutableSetOf<Process>())

    /**
     * Before the window closes: stops the built-in player and Fetch's mpv windows so their last
     * position is saved, the STOP scrobble and media-server report go out, and the account syncs,
     * then waits for that work. The caller bounds the wait.
     */
    suspend fun shutdown() {
        closing = true
        closePlayer()
        val external = externalPlayers.toList()
        external.forEach { runCatching { it.destroy() } }
        // An mpv that ignores the request is killed, so its follower isn't left reading.
        if (external.isNotEmpty()) scope.launch {
            delay(1_500)
            external.filter { it.isAlive }.forEach { runCatching { it.destroyForcibly() } }
        }
        // Each follower saves its last sample, scrobbles, reports and starts a sync as it ends.
        while (playbackFollowers > 0) delay(50)
        endingWork.toList().joinAll()
        syncJob?.join()
        // A badge change made just before closing still reaches the website.
        badgesPushJob?.join()
        // A sync that was already running may have missed the last progress: one more.
        if (syncAgain) {
            syncAccount()
            syncJob?.join()
        }
        // Progress saves run on the IO pool: the last one reaches the disk before the window goes.
        withContext(Dispatchers.IO) { writePendingProgress() }
    }

    /** Playbacks being followed (mpv's window or the built-in player); Ambient Mode waits while any are. */
    var playbackFollowers by mutableStateOf(0)
        private set

    val isPlaying: Boolean get() = playbackFollowers > 0 || playerSession != null || youtube.nowPlaying != null

    // --- Built-in player ---

    /** The built-in player while it's open; null shows the app. */
    var playerSession: PlayerSession? by mutableStateOf(null)
        private set

    /** The refused extra options last reported, so each episode of a binge doesn't say it again. */
    private var refusedMpvOptionsReported: Set<String> = emptySet()

    /**
     * Says which of Settings › Player › Extra mpv options the built-in player didn't take (#761),
     * once per set of them. Options Fetch adds itself aren't the user's to fix and aren't named.
     */
    private fun reportRefusedMpvOptions(refused: List<String>) {
        val own = MpvArgs.splitArgs(settings.player.extraMpvArgs).toSet()
        val theirs = refused.filter { it in own }.toSet()
        if (theirs.isEmpty() || theirs == refusedMpvOptionsReported) return
        refusedMpvOptionsReported = theirs
        message = "The built-in player didn't take these extra mpv options: ${theirs.joinToString(" ")}"
    }

    /** Closes the built-in player; the position up to now is saved as it stops. */
    fun closePlayer() {
        val session = playerSession ?: return
        playerSession = null
        builtInMpris?.close()
        builtInMpris = null
        // The next player opens at this volume, muted or not (#760). Kept on this computer.
        val volume = session.mpv.volume
        val muted = session.mpv.muted
        if (volume != settings.player.volume || muted != settings.player.muted) {
            updateSettings { it.copy(player = it.player.copy(volume = volume, muted = muted)) }
        }
        extras.playerClosed()
        if (session.channel != null) {
            launchJob?.cancel()
            liveTv.stopped()
        }
        session.mpv.stop()
        scope.launch {
            // The stop ends the file's follow, which hands the last position to Continue Watching;
            // libmpv is freed once it has, not after a fixed wait. Anything still holding the
            // session afterwards (a marker being sent) finds it closed and does nothing (#753).
            session.mpv.awaitFollowsEnded()
            withContext(Dispatchers.IO) { session.mpv.close() }
        }
    }

    /** The built-in player's entry in the desktop's "now playing", for media keys (#762). */
    private var builtInMpris: com.fetch.desktop.player.mpris.BuiltInMpris? = null

    private fun showInNowPlaying(session: PlayerSession) {
        builtInMpris?.close()
        builtInMpris = com.fetch.desktop.player.mpris.BuiltInMpris(
            session, scope,
            trailerPlaying = { extras.postPlay?.trailerPlaying == true },
            onNext = ::playNextNow,
            onStop = ::closePlayer
        )
    }

    /** The built-in player being started, shared by every launch that needs it meanwhile (#754). */
    private var sessionStarting: kotlinx.coroutines.Deferred<PlayerSession?>? = null

    /**
     * The open built-in player, or a new one. Starting libmpv suspends for a while, and two
     * launches in that time (a second click on Play, a context-menu Play, the next source) must
     * share one player: two would leave one playing unseen, never closed (#754). The start runs
     * in the app's scope, so a launch that is replaced meanwhile doesn't throw the player away.
     * Null when the built-in player couldn't start (the message says so).
     */
    private suspend fun obtainPlayerSession(): PlayerSession? {
        playerSession?.let { return it }
        val starting = sessionStarting ?: scope.async {
            try {
                val mpv = EmbeddedMpv.createOffThread(
                    preferGpu = settings.player.builtInGpu,
                    // Also given at each load; some only count before mpv starts (#761).
                    startupOptions = MpvArgs.splitArgs(settings.player.extraMpvArgs)
                )
                // The volume and mute the last player closed with (#760).
                mpv.restoreVolume(settings.player.volume, settings.player.muted)
                PlayerSession(mpv).also {
                    playerSession = it
                    showInNowPlaying(it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "The built-in player couldn't start (${e.message}). Using mpv's window."
                null
            } finally {
                sessionStarting = null
            }
        }.also { sessionStarting = it }
        return starting.await()
    }

    /** [stream] went to a player: Settings › Advanced's speed test reads that link. */
    private fun rememberForSpeedTest(stream: Stream, target: PlaybackTarget) {
        val url = ExternalPlayer.playableUrl(stream)?.takeUnless(ExternalPlayer::isYouTubePage) ?: return
        speedTest.played(url, stream.behaviorHints?.proxyHeaders?.request.orEmpty(), target.videoId)
    }

    private suspend fun playEmbedded(
        original: Stream,
        stream: Stream,
        label: String,
        target: PlaybackTarget,
        resume: String?,
        options: List<String>,
        serverStream: ServerStream?,
        segmentsLater: kotlinx.coroutines.Deferred<List<Segment>>?,
        addonSubtitlesLater: kotlinx.coroutines.Deferred<List<String>>?,
        alternatives: List<RankedStream>,
        link: PlayedLink? = null
    ): Boolean {
        val url = ExternalPlayer.playableUrl(stream) ?: run {
            message = "This source has no playable link. Fetch plays direct and debrid links only."
            return true
        }
        val session = obtainPlayerSession() ?: return false
        val sameTitle = session.target?.videoId == target.videoId
        session.title = label
        // Known when the lookup already finished (it often has); otherwise set as it arrives below.
        val segments = segmentsLater?.takeIf { it.isCompleted }?.await().orEmpty()
        session.segments = segments
        session.autoSkip = settings.player.autoSkip
        session.skipButton = settings.player.skipButton
        session.target = target
        session.channel = null
        session.tuning = false
        session.serverSubtitles = serverStream?.subtitles.orEmpty().takeIf { settings.player.subtitleMode != SubtitleMode.OFF }.orEmpty()
        liveTv.stopped()
        session.stream = original
        if (alternatives.isNotEmpty() || !sameTitle) session.sources = alternatives
        if (!sameTitle) {
            session.addonSubtitles = null
            session.addonSubtitlesLoading = false
        }
        session.upNextDismissed = false
        session.resumedFromSec = resume?.toDoubleOrNull()?.takeIf { it > 0 }
        upNextCancelledFor = null
        // Autoplay on or off: the card, the Next button and N offer the next episode; only
        // autoplay starts it by itself (#764).
        session.nextEpisode = target.video
            ?.let { WatchHistory.nextEpisode(target.episodes, it, progress.watched.toSet()) }?.takeIf { isAired(it) }
        val meta = detailMeta?.takeIf { it.id == target.contentId }
        session.description = (target.video?.overview ?: meta?.description)
        session.cast = meta?.cast.orEmpty()
        // The card (and with autoplay, the next episode) comes at the TV's threshold.
        session.upNextAt = { position, duration -> NextEpisodeRules.thresholdReached(position, duration, session.segments, settings.autoPlay) }
        session.advancesAutomatically = { upNextAdvancesAutomatically() }
        if (settings.player.autoplayNextEpisode) session.nextEpisode?.let { extras.seedNextEpisode(target, it) }
        extras.startGuide(target)
        val load = ++session.loads
        val refused = session.mpv.load(url, label, resume, options, stream.behaviorHints?.proxyHeaders?.request.orEmpty(), freshTracks = true)
        rememberForSpeedTest(stream, target)
        reportRefusedMpvOptions(refused)
        watchForStalls(session, load)
        scope.launch { trackMemory.restore(session, target.contentId, { playerSession === session && session.loads == load }, ::loadAddonSubtitles) }
        if (session.loads == 1 && settings.player.videoFit != VideoFit.FIT) setFit(settings.player.videoFit)
        val watch = PositionWatch(session, target, load)
        val skipper = java.util.concurrent.atomic.AtomicReference(
            SkipPlanner(segments, settings.player.autoSkip).takeUnless { it.isEmpty }
        )
        // This file's credits (they may arrive late), not the next file's from the same session.
        val credits = java.util.concurrent.atomic.AtomicReference(creditsStartMs(segments))
        session.creditsOfLoad = load to credits
        follow(
            target,
            serverStream,
            skipper::get,
            link,
            // While this file plays, from the session's segments: a marker reported wrong drops out.
            creditsStartMs = { if (session.loads == load) creditsStartMs(session.segments).also(credits::set) else credits.get() },
            movedOn = { session.upNextMovedOnFrom == load },
            afterEnd = end@{ ending, continued ->
                // A source that wouldn't open: the next one in the ranking, when that's on.
                if (!ending.reachedEnd && ending.last == null && session.mpv.error != null && playerSession === session &&
                    session.loads == load && tryNextSource(session, target, original)
                ) return@end
                // Played to the end and nothing came next: close, as the mpv window would.
                if (ending.reachedEnd && !continued && stillWatching == null && playerSession === session && session.loads == load) closePlayer()
            }
        ) { onPosition, onSample ->
            session.mpv.follow(onPosition = { position -> watch.on(position); onPosition(position) }, onSample = onSample)
        }
        // Playing already: what was still being looked up joins this file as it arrives (#754).
        // Each is taken as it arrives, in whichever order.
        fun stillThisFile() = playerSession === session && session.loads == load
        coroutineScope {
            if (segmentsLater != null && !segmentsLater.isCompleted) launch {
                val late = segmentsLater.await()
                if (stillThisFile() && late.isNotEmpty()) {
                    session.segments = late
                    skipper.set(SkipPlanner(late, settings.player.autoSkip).takeUnless { it.isEmpty })
                    credits.set(creditsStartMs(late))
                }
            }
            if (addonSubtitlesLater != null) launch {
                val late = addonSubtitlesLater.await()
                if (stillThisFile() && late.isNotEmpty()) session.mpv.attachSubtitles(late)
            }
        }
        return true
    }

    /**
     * Follows the built-in player's position (on mpv's thread) for what the TV does near the end:
     * preloading the next episode's sources, starting Up Next at the threshold, and looking up a
     * movie's recommendation. Nothing fires until the position was once away from the end.
     */
    private inner class PositionWatch(val session: PlayerSession, val target: PlaybackTarget, val load: Int) {
        @Volatile private var armed = false
        @Volatile private var preloaded = false
        @Volatile private var upNextStarted = false
        @Volatile private var recommendationLooked = false

        fun on(position: Double) {
            val duration = session.mpv.duration
            if (duration <= 0 || session.loads != load) return
            val ap = settings.autoPlay
            val segments = session.segments
            if (!armed) {
                if (!NextEpisodeRules.isAwayFromEnd(position, duration, segments, ap)) return
                armed = true
            }
            val next = session.nextEpisode
            if (next != null) {
                if (ap.preloadNextEpisode && settings.player.autoplayNextEpisode && !preloaded && NextEpisodeRules.shouldPreload(position, duration, segments, ap, settings.addonTimeoutSeconds)) {
                    preloaded = true
                    scope.launch { preloadEpisode(target, next) }
                }
                if (!upNextStarted && !session.upNextDismissed && NextEpisodeRules.thresholdReached(position, duration, segments, ap)) {
                    upNextStarted = true
                    scope.launch { upNextAtThreshold(session, target, load) }
                }
            } else if (target.video == null && !recommendationLooked && com.fetch.desktop.playback.PostPlayTiming.shouldPrefetch(position, duration, segments, ap)) {
                recommendationLooked = true
                scope.launch { extras.prefetchPostPlay(target) }
            }
        }
    }

    /** Up Next at the threshold in the built-in player: the next episode starts now, as on TV. */
    private suspend fun upNextAtThreshold(session: PlayerSession, target: PlaybackTarget, load: Int) {
        if (playerSession !== session || session.loads != load || session.upNextDismissed) return
        if (!upNextAdvancesAutomatically() || upNextCancelledFor == target.videoId) return
        val video = target.video ?: return
        // The end of the file while the source is looked up or the countdown runs doesn't start
        // the next episode a second time (#757).
        val advance = UpNextAdvance(target.videoId)
        upNextAdvancing = advance
        val started = try {
            continueToNext(target, video, countdown = true)
        } finally {
            if (upNextAdvancing === advance) upNextAdvancing = null
        }
        if (!started && playerSession === session && session.loads == load) {
            // Nothing started (no source, a limit, Cancel): don't try again at the end.
            upNextCancelledFor = target.videoId
            // The file ended meanwhile: close, as the end of the file would have.
            if (advance.fileEnded && stillWatching == null) closePlayer()
        }
    }

    /** Up Next starting the next episode from the threshold, for [videoId]'s file. */
    private class UpNextAdvance(val videoId: String) {
        /** The file played to its end while this was under way. */
        var fileEnded = false
    }

    private var upNextAdvancing: UpNextAdvance? = null

    /** The next episode's sources, looked up ahead ("Preload Next Episode Sources"). */
    private var preloadedEpisode: Pair<String, kotlinx.coroutines.Deferred<List<RankedStream>>>? = null

    private fun preloadEpisode(target: PlaybackTarget, next: Video) {
        if (preloadedEpisode?.first == next.id) return
        preloadedEpisode = next.id to scope.async { rank(streamsFor(target.contentType, next.id, target.name)) }
    }

    /** Sources that failed to open in the built-in player for the title on screen. */
    private val failedSources = mutableSetOf<String>()
    private var failedFor: String? = null

    /**
     * The built-in player couldn't open [failed]: the next eligible source plays, from where it
     * was ([start]). Automatic only with "next source on failure"; [manual] is the error screen's
     * "Try next source" (#764).
     */
    private fun tryNextSource(session: PlayerSession, target: PlaybackTarget, failed: Stream, manual: Boolean = false, start: String? = null): Boolean {
        PlayedLink(target.videoId, failed, null).failed()
        if (!manual && !settings.autoPlay.nextSourceOnFailure) return false
        if (failedFor != target.videoId) {
            failedFor = target.videoId
            failedSources.clear()
        }
        failedSources += failed.stableKey()
        val candidates = session.sources.ifEmpty { sources?.takeIf { it.videoId == target.videoId }?.ranked.orEmpty() }
        val next = candidates.firstOrNull { it.isEligible && ExternalPlayer.canPlay(it.stream) && it.stream.stableKey() !in failedSources } ?: return false
        message = if (manual) "Trying ${next.stream.addonName.ifBlank { "the next source" }}…" else "That source didn't open. Trying ${next.stream.addonName.ifBlank { "the next one" }}…"
        launchPlayback(next.stream, session.title, target, start = start, builtIn = true, alternatives = candidates)
        return true
    }

    // --- Built-in player: recovery (#764) ---

    /** Where a failed file got to, for Retry and the next source; null when it never started. */
    private fun PlayerSession.resumeAfterFailure(): String? =
        mpv.position.takeIf { mpv.playbackStarted && it > 5 }?.toLong()?.toString()

    /** Whether the error screen can retry: the player plays a title's source (not a trailer or YouTube). */
    fun canRecoverPlayback(session: PlayerSession): Boolean =
        session.channel != null || (session.target != null && session.stream != null && session.youTube == null)

    /** The error screen's Retry: the same source again, from where it stopped. */
    fun retryPlayback() {
        val session = playerSession ?: return
        session.channel?.let {
            session.panel = null
            return playChannel(it, picked = session.stream, builtIn = true)
        }
        val target = session.target ?: return
        val stream = session.stream ?: return
        session.panel = null
        launchPlayback(stream, session.title, target, start = session.resumeAfterFailure(), builtIn = true, alternatives = session.sources)
    }

    /** The error screen's "Try next source": the next eligible one, from where it stopped; else the Sources panel. */
    fun tryNextSourceNow() {
        val session = playerSession ?: return
        val target = session.target ?: return
        val failed = session.stream ?: return
        session.panel = null
        if (!tryNextSource(session, target, failed, manual = true, start = session.resumeAfterFailure())) {
            message = "No other source would play. Pick one from All sources."
            session.panel = PlayerPanel.SOURCES
        }
    }

    /**
     * The first-frame and mid-file stall watchdogs for [load] (#764): a file that never starts,
     * or sits in `paused-for-cache` with nothing arriving, stops with an error that offers Retry
     * and the next source. A file that never started also moves on by itself when "next source
     * on failure" is on, as one that won't open does.
     */
    private fun watchForStalls(session: PlayerSession, load: Int) {
        session.watchdog.reset(System.currentTimeMillis())
        fun current() = playerSession === session && session.loads == load
        scope.launch {
            while (current()) {
                delay(com.fetch.desktop.player.PlaybackWatchdog.POLL_INTERVAL_MS)
                if (!current()) return@launch
                val mpv = session.mpv
                if (mpv.failure != null) return@launch
                val verdict = session.watchdog.step(
                    com.fetch.desktop.player.PlaybackWatchdog.Sample(
                        nowMs = System.currentTimeMillis(),
                        started = mpv.playbackStarted,
                        pausedForCache = mpv.pausedForCache,
                        userPaused = mpv.paused,
                        cacheSec = mpv.property("demuxer-cache-time")?.toDoubleOrNull()
                    )
                )
                val kind = when (verdict) {
                    com.fetch.desktop.player.PlaybackWatchdog.Verdict.OK -> continue
                    com.fetch.desktop.player.PlaybackWatchdog.Verdict.NEVER_STARTED -> com.fetch.desktop.player.PlaybackErrorKind.NEVER_STARTED
                    com.fetch.desktop.player.PlaybackWatchdog.Verdict.STALLED -> com.fetch.desktop.player.PlaybackErrorKind.STALLED
                }
                // The error first, so the end of the file that the stop brings is taken as a failure.
                mpv.fail(com.fetch.desktop.player.PlaybackFailure.of(kind))
                mpv.stop()
                return@launch
            }
        }
    }

    // --- Built-in player: sleep timer (#764) ---

    /** The sleep timer, the app's so it carries on into the next episode, as on TV. */
    val sleepTimer = com.fetch.desktop.playback.SleepTimer()

    /** Whether Up Next starts the next episode by itself: autoplay, and no "end of this title" sleep timer. */
    private fun upNextAdvancesAutomatically(): Boolean =
        com.fetch.desktop.playback.UpNextCardRules.advancesAutomatically(settings.player.autoplayNextEpisode, sleepTimer.stopsAtEndOfTitle)

    /** The player's sleep timer menu. */
    fun setSleepTimer(choice: com.fetch.desktop.playback.SleepTimerChoice?) {
        sleepTimer.set(choice)
        // Nothing follows this title now: an Up Next already counting down stops.
        if (sleepTimer.stopsAtEndOfTitle && upNextAdvancing != null) cancelUpNext()
    }

    /** A player opened: a timer that ran out while nothing played doesn't stop it at once. */
    fun sleepTimerPlayerOpened() = sleepTimer.clearIfExpired()

    /** Once a second while the built-in player is open: the prompt when the time's up, the close when it goes unanswered. */
    fun sleepTimerTick() {
        val session = playerSession ?: return
        when (sleepTimer.tick()) {
            com.fetch.desktop.playback.SleepTimer.Tick.SHOW_PROMPT -> {
                session.mpv.pause(true)
                // An Up Next countdown would start the next episode behind the prompt.
                session.upNextDismissed = true
                session.panel = null
            }
            com.fetch.desktop.playback.SleepTimer.Tick.CLOSE -> closePlayer()
            com.fetch.desktop.playback.SleepTimer.Tick.NOTHING -> Unit
        }
    }

    /** The sleep timer's "Are you still watching?": keep watching, 15 more minutes, or stop. */
    fun answerSleepTimer(keepWatching: Boolean, extend: Boolean = false) {
        val session = playerSession
        when {
            !keepWatching -> {
                sleepTimer.cancel()
                closePlayer()
                return
            }
            extend -> sleepTimer.extend()
            else -> sleepTimer.keepWatching()
        }
        session?.mpv?.pause(false)
    }

    // --- Built-in player: switching and panels ---

    /** Plays another source for what's on screen, from where it is now. */
    fun switchSource(ranked: RankedStream) {
        val session = playerSession ?: return
        val target = session.target ?: return
        val at = session.mpv.position.takeIf { it > 5 }?.let { it.toLong().toString() }
        session.panel = null
        com.fetch.tv.core.streams.ranking.PreferNextTime.recordManualPick(
            ranked.stream, session.sources.map { it.stream }.filter(ExternalPlayer::canPlay), settings.rankingRules,
            com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities.Permissive
        )
        launchPlayback(ranked.stream, session.title, target, start = at, builtIn = true, alternatives = session.sources)
    }

    /** Loads the sources for what's playing, for the player's Sources panel. */
    fun loadPlayerSources() {
        val session = playerSession ?: return
        val target = session.target ?: return
        if (session.sources.isNotEmpty() || session.sourcesLoading) return
        session.sourcesLoading = true
        scope.launch {
            try {
                session.sources = rank(streamsFor(target.contentType, target.videoId, target.name, complete = true))
            } finally {
                session.sourcesLoading = false
            }
        }
    }

    /** The tracks picked for each title in the built-in player, for its next episode. */
    val trackMemory = com.fetch.desktop.player.TrackMemory(
        com.fetch.desktop.player.trackMemoryFile(profileDir(profile)),
        trailerPlaying = { extras.postPlay?.trailerPlaying == true }
    )

    /** Every addon subtitle for what's playing, for the player's Subtitles panel. */
    fun loadAddonSubtitles() {
        val session = playerSession ?: return
        val target = session.target ?: return
        if (session.addonSubtitles != null || ServerItemRef.isServerId(target.contentId)) return
        if (session.addonSubtitlesLoading) return
        session.addonSubtitlesLoading = true
        scope.launch {
            val subs = runCatching {
                withContext(Dispatchers.IO) { client.subtitlesBySource(activeAddons, target.contentType, target.videoId, timeoutMs = 8_000) }
            }.getOrDefault(emptyList())
            // Up Next moved on meanwhile: these are the last episode's.
            if (session.target?.videoId != target.videoId) return@launch
            session.addonSubtitles = subs.distinctBy { it.url }.map { AddonSubtitle(it.language, it.url, it.addon) }
                .sortedWith(compareBy({ !preferredSubtitle(it.language) }, { it.language }))
            session.addonSubtitlesLoading = false
        }
    }

    private fun preferredSubtitle(language: String): Boolean {
        val wanted = listOfNotNull(settings.player.subtitleLanguage ?: Locale.getDefault().language, settings.player.secondarySubtitleLanguage)
        return wanted.any { language in MpvArgs.languageCodes(it).split(',') }
    }

    /** Plays [video] of what's on screen (the player's Episodes panel), its best match first. */
    fun playEpisodeInPlayer(video: Video) {
        val session = playerSession ?: return
        val target = session.target ?: return
        session.panel = null
        scope.launch { startEpisode(target, video, viaUpNext = false) }
    }

    /** The Up Next card's "Play now". */
    fun playNextNow() {
        val session = playerSession ?: return
        val target = session.target ?: return
        val next = session.nextEpisode ?: return
        session.upNextDismissed = true
        autoplayRun++
        // As at the threshold: the end of the file during the lookup doesn't start it again (#757).
        val advance = UpNextAdvance(target.videoId)
        upNextAdvancing = advance
        scope.launch {
            val started = try {
                startEpisode(target, next, viaUpNext = true)
            } finally {
                if (upNextAdvancing === advance) upNextAdvancing = null
            }
            if (!started && advance.fileEnded && playerSession === session && stillWatching == null) closePlayer()
        }
    }

    /** The Up Next card's "Cancel": this episode ends without starting the next. */
    fun cancelUpNext() {
        val session = playerSession ?: return
        session.upNextDismissed = true
        upNextCancelledFor = session.target?.videoId
    }

    private var upNextCancelledFor: String? = null

    fun setFit(fit: VideoFit) {
        val session = playerSession ?: return
        session.fit = fit
        session.mpv.setFit(MpvArgs.fitProperties(fit), fill = fit != VideoFit.FIT)
    }

    fun answerStillWatching(keepWatching: Boolean) {
        val prompt = stillWatching ?: return
        stillWatching = null
        if (keepWatching) {
            autoplayRun = 0
            prompt.onContinue()
        } else {
            closePlayer()
        }
    }

    fun answerPlayerChoice(builtIn: Boolean?) {
        playerChoice?.invoke(builtIn)
    }

    /**
     * Sources for a video outside the title page (Up Next, the queue). As on TV
     * they're taken when the stream selection timeout ends, or at the first answer with sources
     * when it's Instant; [complete] waits for every addon (the player's Sources panel).
     */
    private suspend fun streamsFor(type: String, videoId: String, name: String, complete: Boolean = false): List<Stream> = coroutineScope {
        if (ServerItemRef.isServerId(videoId)) return@coroutineScope servers.streamsForItem(videoId)
        val own = async { servers.streams(type, videoId, name, null) }
        val wait = settings.addonTimeoutSeconds
        val collected = mutableListOf<Stream>()
        val answers = client.streamsAsAnswered(activeAddons, type, videoId, timeoutMs = addonRequestTimeoutMs)
        when {
            complete || wait == com.fetch.desktop.data.AutoPlaySettings.TIMEOUT_UNLIMITED -> answers.collect { collected += it.streams }
            wait == 0 -> answers.transformWhile { emit(it); it.streams.isEmpty() }.collect { collected += it.streams }
            else -> withTimeoutOrNull(wait * 1000L) { answers.collect { collected += it.streams } }
        }
        own.await() + collected
    }

    /**
     * Finds and plays [next]'s source for [target]'s show; false when there's none. The binge
     * group of what played comes first, as on TV. With [countdown] (Up Next at the threshold) the
     * card counts down three seconds before it switches, and Cancel stops it.
     */
    private suspend fun startEpisode(target: PlaybackTarget, next: Video, viaUpNext: Boolean, countdown: Boolean = false): Boolean {
        val tag = episodeTag(next.season, next.episode)
        val title = listOfNotNull(tag, next.title.takeIf { it.isNotBlank() }).joinToString(" · ")
        val inPlayer = playerSession
        if (countdown && inPlayer != null) extras.upNextStatus = "Finding a source…"
        else message = if (viaUpNext) "Up Next: $title" else "Loading $title…"
        val preloaded = preloadedEpisode?.takeIf { it.first == next.id }?.second
        preloadedEpisode = null
        val ranked = preloaded?.let { runCatching { it.await() }.getOrNull() } ?: rank(streamsFor(target.contentType, next.id, target.name))
        val ap = settings.autoPlay
        val playing = playingStream
        // "Pick every time" still needs a source for Up Next: it takes the best match.
        val pick = com.fetch.desktop.playback.AutoPlayPicker.nextEpisodePick(
            ranked = ranked,
            mode = settings.autoPlayMode,
            regex = settings.autoPlayRegex,
            hint = playing?.let(com.fetch.desktop.playback.BingeHint::of) ?: rememberedBingeGroup(target.contentId),
            playingFilename = playing?.behaviorHints?.filename,
            preferBingeGroup = ap.preferBingeGroup,
            fallback = ap.nextEpisodeFallback,
            current = target.video?.let { it.season to (it.episode ?: 0) },
            next = next.season to (next.episode ?: 0),
            installedAddonNames = installedAddonNames,
            allowedAddons = ap.allowedAddons
        )
        if (pick == null) {
            extras.upNextStatus = null
            if (ranked.none { it.isEligible }) {
                message = "No source to play ${tag ?: "the next episode"} automatically"
                return false
            }
            // "Fallback when binge group fails" is off: the sources for that episode, as the TV's picker.
            message = "No source from the same group for ${tag ?: "the next episode"}. Pick one."
            closePlayer()
            navigate(Screen.Detail(target.toPreview(), videoId = next.id))
            sourcesPanelOpen = true
            return true
        }
        if (countdown && inPlayer != null) {
            val from = pick.stream.addonName.ifBlank { null }
            for (seconds in 3 downTo 1) {
                extras.upNextStatus = listOfNotNull("Starting in $seconds", from).joinToString(" · ")
                delay(1_000)
                if (playerSession !== inPlayer || upNextCancelledFor == target.videoId || inPlayer.upNextDismissed) {
                    extras.upNextStatus = null
                    return false
                }
            }
        }
        extras.upNextStatus = null
        val label = listOfNotNull(target.name, tag, next.title.takeIf { it.isNotBlank() }).joinToString(" · ")
        val onScreen = playerSession?.takeIf { it.target?.videoId == target.videoId }
        // Stays in the player that's playing: no "Ask every time" between episodes. A screen-time
        // limit refusing it stops the advance, and the episode on screen isn't marked moved on.
        if (!launchPlayback(pick.stream, label, target.copy(video = next), builtIn = playerSession != null, alternatives = ranked)) return false
        // Up Next moving on from the file on screen: that episode counts as watched (#758). Set
        // before the next file loads (that happens in the launch's own coroutine, after this).
        if (viaUpNext) onScreen?.let { it.upNextMovedOnFrom = it.loads }
        return true
    }

    private fun PlaybackTarget.toPreview(): MetaPreview = MetaPreview(
        id = contentId,
        type = ContentType.fromString(contentType),
        rawType = contentType,
        name = name,
        poster = poster,
        posterShape = com.fetch.tv.domain.model.PosterShape.POSTER,
        background = backdrop,
        logo = logo,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )

    /** Whether stopping at [sample] finishes it: the TV's rule with the credits' start, or Up Next moved on (#758). */
    private fun isFinished(sample: MpvProgress.Sample, creditsStartMs: Long?, movedOn: Boolean): Boolean =
        movedOn || WatchProgress.isFinishedAt((sample.positionSec * 1000).toLong(), (sample.durationSec * 1000).toLong(), creditsStartMs)

    /** Where the first credits segment starts, in milliseconds, when one is known. */
    private fun creditsStartMs(segments: List<Segment>): Long? =
        segments.filter { it.type == SegmentType.OUTRO && it.endSec > it.startSec && it.startSec > 0 }
            .minOfOrNull { (it.startSec * 1000).toLong() }

    private fun MpvProgress.Sample.percent(): Float =
        if (durationSec > 0) (positionSec / durationSec * 100).toFloat().coerceIn(0f, 100f) else 0f

    private fun recordProgress(target: PlaybackTarget, sample: MpvProgress.Sample, creditsStartMs: Long?, movedOn: Boolean) {
        val positionMs = (sample.positionSec * 1000).toLong()
        val durationMs = (sample.durationSec * 1000).toLong()
        speedTest.playedLength(target.videoId, durationMs)
        val before = progress
        storeProgress(
            WatchHistory.record(
                progress,
                target,
                positionMs = positionMs,
                durationMs = durationMs,
                now = System.currentTimeMillis(),
                fromFurthest = settings.nextUpFromFurthest,
                creditsStartMs = creditsStartMs,
                movedOn = movedOn
            )
        )
        // Playing a show brings its Next Up back, on every device.
        if (progress != before) clearNextUpDismissal(target.contentId)
        // The website keeps the exact second when it is the watch progress source, as on TV.
        if (websiteKeepsProgress) tracking.savePosition(target, positionMs, durationMs)
    }

    /**
     * Up Next: an episode that played to its end starts the next one's best match. Returns true
     * when something else is starting (or waiting on "Are you still watching?").
     */
    private suspend fun playbackEnded(target: PlaybackTarget, ending: MpvProgress.Ending): Boolean {
        if (!ending.reachedEnd) return false
        // The sleep timer's "end of this title": nothing plays next, and it's done (#764).
        if (sleepTimer.stopsAtEndOfTitle && playerSession?.target?.videoId == target.videoId) {
            sleepTimer.cancel()
            return false
        }
        // Up Next is already starting the next episode from the threshold: it carries on (#757).
        upNextAdvancing?.takeIf { it.videoId == target.videoId }?.let {
            it.fileEnded = true
            return true
        }
        val video = target.video
        val hasNext = video != null && WatchHistory.nextEpisode(target.episodes, video, progress.watched.toSet())?.takeIf { isAired(it) } != null
        // Nothing of this show comes next: the queue plays on, else a movie's recommendation shows.
        if (!hasNext) return queueOrRecommendation(target)
        if (!settings.player.autoplayNextEpisode) return false
        if (upNextCancelledFor == target.videoId) {
            upNextCancelledFor = null
            return false
        }
        return continueToNext(target, video!!, countdown = false)
    }

    /** At the end of something with no next episode: the queue's next item, or the movie's recommendation card. */
    private fun queueOrRecommendation(target: PlaybackTarget): Boolean {
        val head = extras.upcoming(target.videoId).firstOrNull()
        if (head != null && settings.player.autoplayNextEpisode && upNextCancelledFor != target.videoId) {
            if (currentBlock() != null) return false
            playQueueItem(head)
            return true
        }
        upNextCancelledFor = null
        if (target.video != null) return false
        val inPlayer = playerSession?.target?.videoId == target.videoId
        return extras.onMovieEnded(target.videoId, inPlayer) { playRecommendationTrailer(it) }
    }

    /** Starts [video]'s next episode as Up Next does: the autoplay cap, limits and "Are you still watching?" first. */
    private suspend fun continueToNext(target: PlaybackTarget, video: Video, countdown: Boolean): Boolean {
        Parental.strictest(limits.autoplayCap, kidsRules?.autoplayEpisodeCap)?.let { cap ->
            if (autoplayRun >= cap) {
                message = "Up Next stopped after $cap ${if (cap == 1) "episode" else "episodes"} in a row"
                return false
            }
        }
        currentBlock()?.let {
            screenTimeBlock = it
            return false
        }
        // An episode that hasn't aired yet waits in Continue Watching (or Upcoming) instead.
        val next = WatchHistory.nextEpisode(target.episodes, video, progress.watched.toSet())?.takeIf { isAired(it) } ?: return false
        val player = settings.player
        if (player.stillWatching && autoplayRun >= player.stillWatchingEpisodes.coerceAtLeast(1)) {
            val tag = episodeTag(next.season, next.episode)
            stillWatching = StillWatchingPrompt(
                label = listOfNotNull(target.name, tag).joinToString(" · ")
            ) { scope.launch { startEpisode(target, next, viaUpNext = true) } }
            return true
        }
        autoplayRun++
        return startEpisode(target, next, viaUpNext = true, countdown = countdown)
    }

    // --- Playback queue ---

    /** Adds [preview] (a movie, or a show's next episode to watch) to the queue. */
    fun addToQueue(preview: MetaPreview) {
        if (preview.type != ContentType.SERIES) {
            extras.add(com.fetch.tv.core.player.EpisodeQueueItem(
                contentId = preview.id, contentType = preview.apiType, videoId = preview.id, name = preview.name,
                poster = preview.poster, backdrop = preview.background, logo = preview.logo
            ))
            return
        }
        scope.launch {
            // The episode Continue Watching would play, else the first one.
            val meta = detailMeta?.takeIf { it.id == preview.id }
                ?: runCatching { withContext(Dispatchers.IO) { client.meta(activeAddons, preview.rawType, preview.id) } }.getOrNull()
            val videos = meta?.videos.orEmpty()
            val entry = progressFor(preview.id)
            val video = entry?.let { e -> videos.firstOrNull { it.id == e.videoId } } ?: firstEpisode(videos)
            if (video == null) {
                message = "No episodes to queue for ${preview.name}"
                return@launch
            }
            addEpisodeToQueue(preview, video, meta)
        }
    }

    /** Continue Watching's "Add to queue" / "Remove from queue". */
    fun toggleQueued(entry: ProgressEntry) {
        if (extras.isQueued(entry.videoId)) return extras.remove(entry.videoId)
        extras.add(com.fetch.tv.core.player.EpisodeQueueItem(
            contentId = entry.contentId, contentType = entry.contentType, videoId = entry.videoId, name = entry.name,
            season = entry.season, episode = entry.episode, episodeTitle = entry.episodeTitle,
            poster = entry.poster, backdrop = entry.backdrop, logo = entry.logo
        ))
    }

    /** Adds one episode of [preview] to the queue. */
    fun addEpisodeToQueue(preview: MetaPreview, video: Video, meta: Meta? = detailMeta?.takeIf { it.id == preview.id }) {
        extras.add(com.fetch.tv.core.player.EpisodeQueueItem(
            contentId = preview.id, contentType = preview.apiType, videoId = video.id, name = meta?.name ?: preview.name,
            season = video.season, episode = video.episode, episodeTitle = video.title.takeIf { it.isNotBlank() },
            poster = video.thumbnail ?: meta?.poster ?: preview.poster, backdrop = meta?.background ?: preview.background, logo = meta?.logo ?: preview.logo
        ))
    }

    /** Plays [item]: in place when it's the next episode of what's on, otherwise its best match. */
    fun playQueueItem(item: com.fetch.tv.core.player.EpisodeQueueItem) {
        extras.queuePanelOpen = false
        val session = playerSession
        val target = session?.target
        if (session != null && target != null && item.contentId == target.contentId) {
            target.episodes.firstOrNull { it.id == item.videoId }?.let { video ->
                session.upNextDismissed = true
                scope.launch { startEpisode(target, video, viaUpNext = true) }
                return
            }
        }
        scope.launch { playQueued(item) }
    }

    private suspend fun playQueued(item: com.fetch.tv.core.player.EpisodeQueueItem) {
        message = "Loading ${item.label}…"
        val meta = runCatching { withContext(Dispatchers.IO) { client.meta(activeAddons, item.contentType, item.contentId) } }.getOrNull()
        val videos = meta?.videos.orEmpty()
        val video = videos.firstOrNull { it.id == item.videoId }
            ?: videos.firstOrNull { item.season != null && it.season == item.season && it.episode == item.episode }
            ?: item.videoId.takeIf { it != item.contentId }?.let {
                Video(id = it, title = item.episodeTitle.orEmpty(), released = null, thumbnail = null, season = item.season, episode = item.episode, overview = null)
            }
        val target = PlaybackTarget(
            contentId = item.contentId,
            contentType = item.contentType,
            name = meta?.name ?: item.name,
            poster = meta?.poster ?: item.poster,
            backdrop = meta?.background ?: item.backdrop,
            logo = meta?.logo ?: item.logo,
            video = video,
            episodes = videos
        )
        val preview = target.toPreview()
        if (!allowed(meta, preview)) {
            message = "Not available on ${profile.name}"
            return
        }
        val ranked = rank(streamsFor(item.contentType, target.videoId, target.name))
        val pick = pickAuto(ranked) ?: ranked.firstOrNull { it.isEligible }
        if (pick == null) {
            closePlayer()
            message = "No source to play ${item.label} automatically. Pick one below."
            navigate(Screen.Detail(preview, videoId = video?.id))
            return
        }
        val label = listOfNotNull(target.name, video?.let { episodeTag(it.season, it.episode) }, video?.title?.takeIf { it.isNotBlank() }).joinToString(" · ")
        autoplayRun = 0
        launchPlayback(pick.stream, label, target, builtIn = if (playerSession != null) true else null, alternatives = ranked)
    }

    // --- The movie's recommendation ---

    /** Plays the recommendation's trailer in the built-in player, under the card (as the TV's docked window). */
    private fun playRecommendationTrailer(recommendation: com.fetch.desktop.playback.PostPlayRecommendation) {
        val ytId = recommendation.trailerYtId ?: return
        val session = playerSession ?: return playTrailer(ytId, recommendation.title)
        extras.trailerStarted()
        session.segments = emptyList()
        session.nextEpisode = null
        session.upNextAt = null
        session.title = "${recommendation.title} (trailer)"
        val load = ++session.loads
        session.mpv.load(
            "https://www.youtube.com/watch?v=$ytId",
            session.title,
            null,
            listOf("--ytdl=yes", "--ytdl-format=${com.fetch.desktop.youtube.YouTubePlayback.ytdlFormat(1080)}"),
            emptyMap()
        )
        scope.launch {
            withContext(Dispatchers.IO) { session.mpv.follow { } }
            if (playerSession === session && session.loads == load) extras.trailerEnded()
        }
    }

    /** The card's Play: the recommendation's page, starting its best match (a show opens its page). */
    fun playRecommendation(recommendation: com.fetch.desktop.playback.PostPlayRecommendation, details: Boolean = false) {
        closePlayer()
        extras.clearPostPlay()
        val preview = recommendation.preview
        navigate(Screen.Detail(preview, autoPlay = !details && preview.type != ContentType.SERIES))
    }

    /** The card's trailer button. */
    fun recommendationTrailer(recommendation: com.fetch.desktop.playback.PostPlayRecommendation) {
        val ytId = recommendation.trailerYtId ?: return
        if (playerSession != null && extras.postPlay?.inPlayer == true) playRecommendationTrailer(recommendation)
        else playTrailer(ytId, recommendation.title)
    }

    /** The card's Back: before the end, the movie plays on; after it, the player closes. */
    fun closeRecommendation() {
        val session = playerSession
        val ended = session == null || session.mpv.duration <= 0 || session.mpv.duration - session.mpv.position < 1.0 || extras.postPlay?.trailerPlayed == true
        extras.dismissPostPlay()
        if (ended && extras.postPlay?.inPlayer == true) closePlayer()
    }

    private companion object {
        const val MAX_RECENT_SEARCHES = 10
        const val FILTER_ROW_PAGE = 40
        /** How long Undo shows after "Remove from Continue Watching", as on TV. */
        const val CW_REMOVAL_UNDO_MS = 6_000L
        const val AIRING_RECHECK_MS = 6 * 60 * 60 * 1000L

        /** How long the addons get to list a show's episodes for Trakt's numbering, loading included. */
        const val ADDON_EPISODES_TIMEOUT_MS = 20_000L
        /** How often Trakt and Simkl are synced while Fetch runs. */
        const val TRACKING_SYNC_INTERVAL_MS = 15 * 60 * 1000L
        /** How often a playing channel is looked at, and how many looks between saves of its screen time. */
        const val LIVE_POLL_MS = 500L
        const val LIVE_TICKS_PER_SAVE = 20
        /** At most this often a media server hears where playback is, as on the TV. */
        const val SERVER_REPORT_MS = 10_000L
        const val UPDATE_RECHECK_MS = 6 * 60 * 60 * 1000L
        /** In each profile's folder, beside `synced-keys.json`. */
        const val SETTINGS_BASE_FILE = "synced-settings.json"
    }
}

/**
 * The source Play starts in [mode], by the TV's rules (shared): the best match, the first source
 * the stream rules allow in addon order, or the first of those whose addon, name, title,
 * description or link matches [regex] (any case). Null for manual or no match.
 */
fun pickSource(ranked: List<RankedStream>, mode: AutoPlayMode, regex: String): RankedStream? =
    DesktopAutoPlaySelection.pickFromRanked(ranked, mode.toShared(), regex)

/** Whether [preview] comes out later: a release date after today, or a year after this one. */
fun isUnreleased(preview: MetaPreview, today: LocalDate = LocalDate.now()): Boolean {
    preview.released?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { return it.isAfter(today) }
    val year = yearOf(preview.releaseInfo) ?: return false
    return year > today.year
}

/** Whether an episode has aired: no date counts as aired. */
fun isAired(video: Video, today: LocalDate = LocalDate.now()): Boolean =
    video.released?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { !it.isAfter(today) } ?: true

/** The first year in a release line such as "2008–2013". */
fun yearOf(releaseInfo: String?): Int? = releaseInfo?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }

/** The first episode of the first real season (season 0 holds specials), or null for a movie. */
fun firstEpisode(videos: List<Video>): Video? {
    val episodes = videos.filter { it.season != null }
    if (episodes.isEmpty()) return null
    val season = episodes.mapNotNull { it.season }.filter { it > 0 }.minOrNull() ?: episodes.mapNotNull { it.season }.min()
    return episodes.filter { it.season == season }.minByOrNull { it.episode ?: Int.MAX_VALUE }
}
