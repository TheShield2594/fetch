package com.fetch.tv.kit

import platform.Foundation.NSBundle
import kotlinx.datetime.LocalDate
import com.fetch.tv.core.player.autosync.AutoSyncCandidate
import com.fetch.tv.core.player.autosync.AutoSyncLiveRun
import com.fetch.tv.core.player.autosync.CueParser
import com.fetch.tv.core.sync.SyncedExperience
import com.fetch.tv.core.util.formatFixed
import com.fetch.tv.core.util.releaseWatchedAt
import com.fetch.tv.core.util.watchedAtFor
import com.fetch.tv.core.util.WatchedWhen
import com.fetch.tv.data.history.DevicePosition
import com.fetch.tv.data.history.ResumeChoices
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.data.ratings.EpisodeRatingsClient
import com.fetch.tv.data.home.HomeChartMemory
import com.fetch.tv.data.history.NewEpisodes
import com.fetch.tv.core.addon.AddonUrls
import com.fetch.tv.core.addon.isConfigurable
import com.fetch.tv.core.streams.AddonTimeout
import com.fetch.tv.core.detail.MoreLikeThisChoice
import com.fetch.tv.core.streams.CompiledStreamBadgeFilter
import com.fetch.tv.core.streams.PlainSpecWords
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.core.streams.inPlainWords
import com.fetch.tv.core.streams.RegexGuard
import com.fetch.tv.core.streams.STREAM_BADGE_IMPORT_LIMIT
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeRulesParser
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.core.streams.SyncedStreamBadges
import com.fetch.tv.core.streams.streamSizeBadgeLabel
import com.fetch.tv.core.streams.ranking.RankingRuleRows
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamTitleParser
import com.fetch.tv.core.streams.ranking.SyncedRankingRules
import com.fetch.tv.core.streams.supportsResource
import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.backup.BackupProfile
import com.fetch.tv.data.backup.TvBackupFormat
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.NextUpHiding
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.history.viewingActivity as viewingActivityOf
import com.fetch.tv.data.history.NextToWatch
import com.fetch.tv.data.history.ShuffleContinueWatching
import com.fetch.tv.data.history.episodeTag
import com.fetch.tv.data.history.remainingLabel
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHealth
import com.fetch.tv.data.remote.addon.AddonHealthSort
import com.fetch.tv.data.remote.addon.sortByHealth
import com.fetch.tv.data.remote.addon.create
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.data.website.api.WebsiteHelpReport
import com.fetch.tv.data.website.api.WebsiteHelpReportAddon
import com.fetch.tv.data.website.api.WebsiteHelpReportRow
import com.fetch.tv.domain.checks.DeviceChecks
import com.fetch.tv.domain.checks.SkewUnit
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS
import com.fetch.tv.domain.model.CustomThemeColors
import com.fetch.tv.domain.model.DEFAULT_APP_THEME
import com.fetch.tv.domain.model.ThemeSelection
import com.fetch.tv.domain.model.availableAppThemes
import com.fetch.tv.domain.model.formatHexColor
import com.fetch.tv.domain.model.parseHexColor
import com.fetch.tv.domain.model.resolveAppTheme
import com.fetch.tv.domain.settings.SettingsSearchCandidate
import com.fetch.tv.domain.settings.SettingsSearchMatcher
import com.fetch.tv.domain.search.SearchHistory
import com.fetch.tv.ui.brand.BrandPalette
import com.fetch.tv.ui.brand.CustomThemeLook
import kotlinx.serialization.Serializable
import com.fetch.tv.domain.model.AmbientFace
import com.fetch.tv.domain.model.AmbientModeCodec
import com.fetch.tv.domain.model.AmbientModeSettings
import com.fetch.tv.domain.model.AmbientSlides
import com.fetch.tv.domain.model.catalogRowLegacyKey
import com.fetch.tv.domain.filterrows.FilterRow
import com.fetch.tv.domain.filterrows.FilterRowSource
import com.fetch.tv.domain.filterrows.FilterRows
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveProgramme
import com.fetch.tv.domain.livetv.LiveTvAddons
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.domain.livetv.XmltvGuide
import com.fetch.tv.domain.livetv.XmltvReader
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.requiredBrowseExtraArgs
import com.fetch.tv.domain.model.EpisodeShuffle
import com.fetch.tv.domain.model.RandomEpisodePicker
import com.fetch.tv.domain.model.ShuffleSurface
import com.fetch.tv.domain.model.requiresExtra
import com.fetch.tv.domain.model.supportsExtra
import com.fetch.tv.data.remote.http.ByteTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.remote.http.KtorTransport
import com.fetch.tv.data.tmdb.TmdbCertifications
import com.fetch.tv.data.tmdb.TmdbPeople
import com.fetch.tv.data.tmdb.SyncedTmdbSuggestions
import com.fetch.tv.data.tmdb.SuggestionReason
import com.fetch.tv.data.tmdb.TmdbSuggestion
import com.fetch.tv.data.tmdb.TmdbBecauseYouWatched
import com.fetch.tv.data.tmdb.DiscoverFilters
import com.fetch.tv.data.tmdb.DiscoverMemory
import com.fetch.tv.data.tmdb.SavedDiscoverFilters
import com.fetch.tv.data.tmdb.DiscoverSort
import com.fetch.tv.data.tmdb.DiscoverRules
import com.fetch.tv.data.tmdb.SyncedTmdbDiscover
import com.fetch.tv.data.tmdb.TmdbDiscover
import com.fetch.tv.data.tmdb.TmdbTrailers
import com.fetch.tv.data.tmdb.TmdbEnrichment
import com.fetch.tv.data.tmdb.TmdbMetadata
import com.fetch.tv.data.tmdb.TmdbTitle
import com.fetch.tv.core.sync.SyncedTmdbSettings
import com.fetch.tv.core.sync.SyncedSettingRow
import com.fetch.tv.core.sync.SyncedSettingRows
import com.fetch.tv.domain.model.TmdbSettings
import com.fetch.tv.data.tmdb.SyncedTmdbTrailers
import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.KidsScreenTimeStatus
import com.fetch.tv.core.parental.ParentPinGate
import com.fetch.tv.data.youtube.HeroTrailer
import com.fetch.tv.data.youtube.SyncedHeroTrailer
import com.fetch.tv.data.youtube.SyncedTrailerAutoplay
import com.fetch.tv.data.youtube.SyncedTrailerButton
import com.fetch.tv.data.youtube.TrailerAutoplay
import com.fetch.tv.data.youtube.TrailerResult
import com.fetch.tv.data.youtube.YouTubeTrailers
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.mediaserver.client.DeviceMediaServers
import com.fetch.tv.data.mediaserver.client.ServerAccount
import com.fetch.tv.data.mediaserver.client.ServerAccountStore
import com.fetch.tv.data.mediaserver.client.ServerClientInfo
import com.fetch.tv.data.mediaserver.client.LIVE_RECORDING_LIMIT
import com.fetch.tv.data.mediaserver.client.ServerKind
import com.fetch.tv.data.mediaserver.client.ServerResume
import com.fetch.tv.data.tracking.RemoteListItem
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.SyncedTrackingOptions
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.OutboxKind
import com.fetch.tv.data.tracking.OutboxOutcome
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.repository.ShowNumberings
import com.fetch.tv.data.repository.remapTraktReads
import com.fetch.tv.data.repository.toEpisodeMappingEntries
import com.fetch.tv.data.website.FETCH_WEBSITE_PROVIDER_STORAGE_ID
import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.core.tracking.StremioImporter
import com.fetch.tv.core.tracking.StremioLinkException
import com.fetch.tv.core.tracking.importPlaybackTarget
import com.fetch.tv.ui.screens.player.PlayerSubtitleCueParser
import com.fetch.tv.data.stremio.StremioAccountClient
import com.fetch.tv.core.tracking.TrackingImportSnapshot
import com.fetch.tv.core.tracking.TrackingImportSnapshots
import com.fetch.tv.core.tracking.planTrackingImport
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.buildTrackingMediaReference
import com.fetch.tv.data.anime.ANIME_WATCHED_PERCENT
import com.fetch.tv.data.anime.AniListClient
import com.fetch.tv.data.anime.AnimeEntryLookup
import com.fetch.tv.data.anime.SimklAnimeIds
import com.fetch.tv.core.player.PlayerExtrasSettings
import com.fetch.tv.core.home.BestMatchPick
import com.fetch.tv.core.home.ReadyRules
import com.fetch.tv.core.streams.SourceStatus
import com.fetch.tv.core.streams.SourceStatusRules
import com.fetch.tv.core.home.SpotlightRules
import com.fetch.tv.core.addon.MetaAddonOrder
import com.fetch.tv.core.sync.CustomPosterScreens
import com.fetch.tv.core.sync.SyncedLayoutSettings
import com.fetch.tv.core.sync.PendingNextUpDismissals
import com.fetch.tv.core.sync.SyncedNextUpDismissals
import com.fetch.tv.core.sync.SyncedHomeRowPins
import com.fetch.tv.core.sync.LiveTvChanges
import com.fetch.tv.core.sync.SyncedLiveTv
import com.fetch.tv.core.livetv.LiveStreamMemory
import com.fetch.tv.core.livetv.LiveTvGuideSearch
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.SportsLeague
import com.fetch.tv.domain.livetv.LiveGuideWindow
import com.fetch.tv.data.website.device.HomeRowOrder
import com.fetch.tv.data.local.NextUpDismissal
import com.fetch.tv.data.local.NextUpDismissals
import com.fetch.tv.core.util.isUnreleased
import com.fetch.tv.core.player.EpisodeQueue
import com.fetch.tv.core.player.EpisodeQueueItem
import com.fetch.tv.core.player.PostPlayRules
import com.fetch.tv.core.player.SubtitlePreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import com.fetch.tv.core.player.StillWatching
import com.fetch.tv.core.player.SyncedPlayerDisplay
import com.fetch.tv.core.player.SyncedPlayerExtras
import com.fetch.tv.data.parental.ParentalGuide
import com.fetch.tv.data.parental.ParentalWarning
import com.fetch.tv.core.player.NextSourceRules
import com.fetch.tv.core.player.RememberedBingeGroup
import com.fetch.tv.core.player.StreamAutoPlaySelection
import com.fetch.tv.core.player.AudioLanguagePreference
import com.fetch.tv.core.player.AutoPlayPattern
import com.fetch.tv.core.player.RememberedTrackPick
import com.fetch.tv.core.player.RememberedTrackStore
import com.fetch.tv.core.player.RememberedTracks
import com.fetch.tv.core.player.SubtitleLanguages
import com.fetch.tv.core.player.TrackCandidate
import com.fetch.tv.core.player.DirectAutoPlay
import com.fetch.tv.core.player.MpvAudioDynamicsFilter
import com.fetch.tv.core.player.PlayerControlSettings
import com.fetch.tv.core.player.StreamAutoPlaySettings
import com.fetch.tv.core.player.SyncedPlayerControls
import com.fetch.tv.core.player.SyncedStreamAutoPlay
import com.fetch.tv.core.player.StreamLinkMemory
import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.core.streams.ranking.StreamRanker
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.data.skip.AniSkipSegments
import com.fetch.tv.data.skip.AnimeSkipSegments
import com.fetch.tv.data.skip.IntroDbSegments
import com.fetch.tv.data.skip.PlaybackExtras
import com.fetch.tv.data.skip.SkipMarkerRules
import com.fetch.tv.data.skip.SkipMarkerTarget
import com.fetch.tv.data.skip.SkipSegmentSources
import com.fetch.tv.data.mal.MalClient
import com.fetch.tv.data.mdblist.MdbListAccountClient
import com.fetch.tv.data.mdblist.MdbListAuth
import com.fetch.tv.data.mdblist.MdbListHttp
import com.fetch.tv.data.mdblist.sync.MdbListSyncClient
import com.fetch.tv.data.mdblist.MdbListItem
import com.fetch.tv.data.mdblist.MdbListList
import com.fetch.tv.data.mdblist.MdbListRatingsLookup
import com.fetch.tv.data.mdblist.formatMdbListRating
import com.fetch.tv.data.mdblist.mdbListProviderLabel
import com.fetch.tv.data.mdblist.mdbListSettingsFromSynced
import com.fetch.tv.data.mdblist.valueOf
import com.fetch.tv.data.tracking.SimklClient
import com.fetch.tv.data.website.FetchProviderKeys
import com.fetch.tv.data.website.WebsiteList
import com.fetch.tv.data.website.WebsiteListItem
import com.fetch.tv.data.website.websiteListDescription
import com.fetch.tv.data.website.fetchWebsiteContentId
import com.fetch.tv.data.website.isFetchWebsiteImdbId
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.MDBListSettings
import com.fetch.tv.data.tracking.SimklConfig
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.tracking.TraktConfig
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.tracking.effectiveProgressSource
import com.fetch.tv.data.tracking.nextUp
import com.fetch.tv.data.tracking.playbackForSource
import com.fetch.tv.data.tracking.toProgressEntry
import com.fetch.tv.data.tracking.trackedItem
import com.fetch.tv.data.tracking.videoIds
import com.fetch.tv.data.stats.LocalTitle
import com.fetch.tv.data.stats.LocalWatchHistories
import com.fetch.tv.data.stats.LocalWatchHistory
import com.fetch.tv.data.stats.LocalWatchStats
import com.fetch.tv.data.website.PairingHubClient
import com.fetch.tv.data.website.api.WebsiteRatedTitle
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.FetchWebsiteProgress
import com.fetch.tv.data.website.api.WebsiteScrobbleAction
import com.fetch.tv.data.website.api.WebsiteWatchTracker
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.data.website.device.DeviceAccount
import com.fetch.tv.data.website.device.DeviceAddon
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceHomeRows
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.data.website.device.PairingOutcome
import com.fetch.tv.data.website.device.PairingStep
import com.fetch.tv.data.website.device.ProfileEdit
import com.fetch.tv.data.website.device.UnlockResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.fetch.tv.data.calendar.LocalCalendar
import com.fetch.tv.data.calendar.TmdbCalendar
import com.fetch.tv.data.lists.LocalList
import com.fetch.tv.data.lists.LocalListItem
import com.fetch.tv.data.lists.LocalLists
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlin.time.Instant
import com.fetch.tv.data.collections.CollectionSources
import com.fetch.tv.data.collections.CollectionEdits
import com.fetch.tv.domain.model.TmdbCollectionSort
import com.fetch.tv.domain.model.TmdbCollectionFilters
import com.fetch.tv.domain.model.TmdbCollectionSourceType
import kotlinx.serialization.json.JsonArray
import kotlin.random.Random
import com.fetch.tv.data.collections.CollectionsCodec
import com.fetch.tv.data.collections.SourcePage
import com.fetch.tv.data.collections.TmdbCollectionSources
import com.fetch.tv.data.collections.TmdbHttpSource
import com.fetch.tv.data.tracking.TraktListPage
import com.fetch.tv.domain.model.AddonCatalogCollectionSource
import com.fetch.tv.domain.model.Collection as FetchCollection
import com.fetch.tv.domain.model.CollectionFolder
import com.fetch.tv.domain.model.CollectionSource
import com.fetch.tv.domain.model.FetchListCollectionSource
import com.fetch.tv.domain.model.LocalListCollectionSource
import com.fetch.tv.domain.model.TmdbCollectionMediaType
import com.fetch.tv.domain.model.TmdbCollectionSource
import com.fetch.tv.domain.model.TraktCollectionSource
import com.fetch.tv.domain.model.TraktListSort
import com.fetch.tv.domain.model.TraktSortHow
import com.fetch.tv.domain.model.skipStep
import com.fetch.tv.core.streams.ranking.sourceRulesFor
import com.fetch.tv.core.streams.ranking.SourceRule
import com.fetch.tv.core.player.HlsQuality
import com.fetch.tv.core.streams.ranking.PreferNextTime
import com.fetch.tv.core.streams.ranking.PreferenceSuggestion

/** A request in flight; cancel it when its screen goes away. (Not "Cancellable": Combine has one.) */
class FetchRequest internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}

/**
 * What the Apple TV app calls into. Each call takes a completion that runs on the main queue
 * with either a result or an error message, never both; a cancelled call doesn't complete.
 * Callbacks rather than suspend functions: they are plain closures in Swift, with no Kotlin
 * coroutine types in the header (SKIE, which would bridge those, lags new Kotlin releases).
 * Swift wraps them in `async` functions with `withCheckedThrowingContinuation`.
 *
 * Use it from the main thread only.
 */
class FetchKit internal constructor(
    private val addons: AddonClient,
    private val scope: CoroutineScope,
    private val files: DeviceFiles,
    secrets: DeviceSecrets,
    http: HttpTransport,
    deviceName: String,
    private val now: () -> Long = ::currentTimeMillis,
    hubUrl: String = PairingHubClient.DEFAULT_URL,
    traktConfig: TraktConfig = TraktConfig(clientId = ""),
    simklConfig: SimklConfig = SimklConfig(clientId = ""),
    appVersion: String = "dev",
    mdbListClientId: String = "",
    aniListClientId: String = "",
    malClientId: String = "",
    malRedirectUri: String = ""
) {
    /** Keeps nothing on disk and no sign-in: everything is forgotten when the app quits. */
    constructor() : this(AddonClient.create(), MainScope(), MemoryFiles(), MemorySecrets(), KtorTransport(), "Apple TV")

    /**
     * Keeps profiles, their addons and watch progress in [storageDirectory] (the app's
     * Application Support folder), and the sign-ins to a Fetch website, Trakt and Simkl in
     * [secrets] (the Keychain). [deviceName] is what the website calls this Apple TV until renamed
     * there. [traktClientId],
     * [simklClientId], [mdbListClientId], [aniListClientId] and [malClientId] come from the build;
     * blank leaves that service out. [malRedirectUri] is MyAnimeList's callback page; blank is
     * this repository's.
     * [appVersion] goes in the User-Agent they see.
     */
    constructor(
        storageDirectory: String,
        secrets: SecretStore,
        deviceName: String,
        traktClientId: String,
        simklClientId: String,
        mdbListClientId: String,
        aniListClientId: String,
        malClientId: String,
        malRedirectUri: String,
        appVersion: String
    ) : this(
        AddonClient.create(), MainScope(), FolderFiles(storageDirectory), SecretStoreAdapter(secrets), KtorTransport(), deviceName,
        traktConfig = TraktConfig(clientId = traktClientId.trim()),
        simklConfig = SimklConfig(clientId = simklClientId.trim()),
        appVersion = appVersion,
        mdbListClientId = mdbListClientId.trim(),
        aniListClientId = aniListClientId.trim(),
        malClientId = malClientId.trim(),
        malRedirectUri = malRedirectUri.trim()
    )

    private val account = DeviceAccount(files, secrets, http, deviceName, now, hubUrl)

    /** How the addons answer: told of every request the addon client makes. */
    private val addonHealthLog = AddonHealthLog(files, scope, now).also { addons.health = it }

    private val trakt = TraktLink(
        TraktClient(http, traktConfig, appVersion = appVersion),
        available = traktConfig.available,
        secrets = secrets,
        now = now,
        profileIdOf = { slot -> account.profile(slot)?.websiteId }
    )

    private val simkl = SimklLink(
        SimklClient(http, simklConfig, appVersion = appVersion),
        available = simklConfig.available,
        secrets = secrets,
        now = now,
        profileIdOf = { slot -> account.profile(slot)?.websiteId }
    )

    private val mdbListHttp = MdbListHttp(http, appVersion = appVersion, clock = now)
    private val mdbListRatings = MdbListRatingsLookup(mdbListHttp)

    private val mdbList = MdbListLink(
        MdbListAccountClient(mdbListHttp, mdbListClientId),
        MdbListSyncClient(mdbListHttp),
        available = mdbListClientId.isNotBlank(),
        secrets = secrets,
        clock = now,
        profileIdOf = { slot -> account.profile(slot)?.websiteId }
    )

    private val aniListClient = AniListClient(http)

    /**
     * Finds what is playing on AniList and MyAnimeList. IMDb-listed shows are matched through
     * Simkl's anime mapping, with only its client id.
     */
    private val simklAnimeIds = SimklAnimeIds(http, simklConfig.clientId, appVersion).takeIf { it.available }

    private val animeLookup = AnimeEntryLookup(aniListClient, simklAnimeIds)

    /** Intro, recap and credits times for the player: IntroDB, and for anime Anime-Skip and AniSkip. */
    /** The Keychain, for this Apple TV's own keys (the IntroDB server and API key). */
    private val deviceSecrets: DeviceSecrets = secrets

    private val skipSources = SkipSegmentSources(IntroDbSegments(http) { introDbServer() }, AniSkipSegments(http), AnimeSkipSegments(http), simklAnimeIds)

    private val aniList = AniListLink(
        aniListClient,
        animeLookup,
        clientId = aniListClientId,
        secrets = secrets,
        clock = now,
        profileIdOf = { slot -> account.profile(slot)?.websiteId }
    )

    private val mal = MalLink(
        MalClient(http, malClientId, malRedirectUri, now),
        animeLookup,
        secrets = secrets,
        clock = now,
        profileIdOf = { slot -> account.profile(slot)?.websiteId }
    )

    private val serverQuality = ServerQualityStore(files)

    /** The open profile's Jellyfin, Emby and Plex servers. */
    private val servers = DeviceMediaServers(
        http,
        ServerClientInfo("Fetch for Apple TV", appVersion, DeviceMediaServers.deviceId(files), deviceName, "tvOS"),
        ServerAccountStore(secrets) { slot -> account.profile(slot)?.websiteId },
        now,
        maxBitrateKbps = serverQuality::read
    )

    /** Hides what the open profile may not see, with TMDB's ratings (the profile's TMDB key). */
    private val parental = ParentalGate(
        scope, files, TmdbCertifications(http, { providerKey(FetchProviderKeys.TMDB) }), now
    )

    /** A kids profile's daily allowance and bedtime on this Apple TV. */
    private val screenTime = ScreenTimeKeeper(files, now)

    /** Synced settings and API keys a profile changed on this Apple TV while it isn't signed in to a website. */
    private val deviceSettings = DeviceSettingsStore(files)
    private val addonTimeouts = AddonTimeoutStore(files)
    private val deviceKeys = DeviceProviderKeys(secrets)

    /**
     * The open profile's synced settings: the website's while paired, else those changed on this
     * Apple TV (Settings › Layout, Details, TMDB, MDBList, Anime Skip), as the Android TV keeps
     * its own until it pairs. Null while unpaired with none changed here: the defaults then.
     */
    private fun syncedJson(): JsonObject? =
        if (account.isPaired) account.settings(currentSlot).settings else deviceSettings.read(currentSlot)

    /** The open profile's API key [name]: the website's while paired, else the one typed on this Apple TV. */
    private fun providerKey(name: String): String? =
        if (account.isPaired) account.providerKey(currentSlot, name) else deviceKeys.read(currentSlot)[name]

    /** The open profile's age limit and kids rules, from the website; none while unpaired. */
    private fun limits(): ProfileLimits = if (account.isPaired) ProfileLimits.of(account.profile(currentSlot)) else ProfileLimits.None

    /** [rows] with what the profile may not see taken out; a row left empty goes. */
    private suspend fun allowedRows(rows: List<CatalogRow>): List<CatalogRow> {
        val limits = limits()
        if (!limits.filters) return rows
        return coroutineScope {
            rows.map { row -> async { row.with(parental.filter(row.items, limits) { it.toRef() }) } }
                .awaitAll().filter { it.items.isNotEmpty() }
        }
    }

    /** MDBList ratings read this session, by `type:imdb`; an empty one when MDBList had none. */
    private val ratingsRead = HashMap<String, MDBListRatings>()

    /** Each tracker's reads and hand-made marks for the open profile: Trakt's, then Simkl's. */
    private val traktSync = TrackerSync(trakt)
    private val simklSync = TrackerSync(simkl)
    private val mdbListSync = TrackerSync(mdbList)
    private val syncs = listOf(traktSync, simklSync, mdbListSync)

    /**
     * Each profile's tracker writes that didn't get through, kept on disk and sent again (the
     * Android TV's `ScrobbleOutbox`): finishes for AniList, MyAnimeList, Trakt, Simkl and
     * MDBList, and Continue Watching removals for those and the website.
     */
    private val dismissalStore = NextUpDismissalStore(files)
    private val outbox = KitOutbox(files, scope, now) { slot, entry -> sendOutboxEntry(slot, entry) }

    /** The profile in use; its addons and watch progress are the ones loaded. */
    var currentSlot: Int = account.profilesFile.lastSlot?.takeIf { account.profile(it) != null } ?: DeviceProfile.PRIMARY_SLOT
        private set

    /** The current profile's addons that loaded, in its order, by addon id. */
    private val installed = LinkedHashMap<String, Addon>()

    /** The address each loaded addon is kept under in the profile's list, by addon id. */
    private val installedUrls = HashMap<String, String>()

    /** The profile's badge packs, compiled once until they change. */
    private val badgeMatcher = BadgeMatcher()

    /** Detail pages opened, by id, so playback progress can be saved against their episodes. */
    private val metas = HashMap<String, Meta>()

    /** The website profile whose state is loaded for [currentSlot]; null while unpaired. */
    private var loadedProfileId: String? = account.profile(currentSlot)?.websiteId

    /** Bumped whenever a different profile's state loads, so work begun for the last one is dropped. */
    private var profileGeneration = 0

    /** Bumped by every change made here to the profile's addon list, so a load begun before it starts again. */
    private var addonsRevision = 0

    private var progressStore = progressStoreFor(currentSlot)

    private var progress: ProgressFile = progressStore.load()

    /** Where this Apple TV itself stopped each video, for "Resume from where?"; never synced. */
    private var devicePositions = devicePositionStoreFor(currentSlot)

    /** The answers to "Resume from where?" since the app opened: true for this Apple TV's position. */
    private val resumeAnswers = HashMap<String, Boolean>()

    /**
     * Each profile's watch state on the website, by slot and website profile, for as long as the
     * sign-in lasts: a finish the website didn't take waits in its profile's tracker across
     * switches, to be sent when that profile is open again.
     */
    private val trackers = HashMap<Pair<Int, String?>, WebsiteWatchTracker>()

    /** The current profile's watch state on the website: read, merged in, and written by playback. */
    private var tracker = trackerFor(currentSlot)

    /** When each show's episode list was last looked up for Next Up, by content id. */
    private val airingChecked = HashMap<String, Long>()

    /**
     * The episodes of the shows in Continue Watching (and caught up), as last looked up for Next
     * Up, by content id: what Home's shuffled pick is made from for a show whose page isn't open.
     */
    private val showEpisodes = HashMap<String, List<com.fetch.tv.domain.model.Video>>()

    /**
     * The episode lists, in the addon's numbering, of shows whose Trakt reads were put in it
     * ([traktInAddonNumbers]), by IMDb id, for the open profile.
     */
    private val traktNumberings = HashMap<String, List<com.fetch.tv.data.repository.EpisodeMappingEntry>>()

    /** Bumped each time Home is shown: a shuffling show's card picks another episode for the new visit. */
    private var homeShuffleVisit = 0L

    /**
     * The tracking service whose resume points Continue Watching last kept (null: none), once
     * [sourceApplied] since the profile opened.
     */
    private var appliedKeep: String? = null
    private var sourceApplied = false

    // --- The Fetch website and profiles ---

    /** Paired with a Fetch website: profiles, addons and watch state follow it. */
    val isPaired: Boolean get() = account.isPaired

    /** The website's API address while paired. */
    val serverAddress: String? get() = account.session?.serverUrl

    /** The name the website knows this Apple TV by while paired. */
    val pairedDeviceName: String? get() = account.session?.deviceName

    /** The website signed this Apple TV out since it was last opened; say so once. */
    val wasSignedOutByWebsite: Boolean get() = account.profilesFile.signedOutByWebsite

    fun dismissSignedOutNotice() = account.dismissSignedOutNotice()

    /**
     * Pairs through watchfetch.tv: [onCode] gets the code to show (and again once a website
     * confirmed it, with its address to accept: see [answerPairing]), then [completion] how it
     * ended.
     */
    fun pairViaHub(onCode: (PairingCode) -> Unit, completion: (PairingResult?, String?) -> Unit): FetchRequest =
        run(completion) {
            val answer = CompletableDeferred<Boolean>()
            pairingAnswer = answer
            pairingResult(account.pairViaHub(steps(onCode)) { answer.await() }).also { newSession() }
        }

    /** What the pairing under way is waiting for once it shows a website's address. */
    private var pairingAnswer: CompletableDeferred<Boolean>? = null

    /** Whether to sign in at [PairingCode.confirmAddress]. */
    fun answerPairing(accept: Boolean) {
        pairingAnswer?.complete(accept)
    }

    /** Pairs with the Fetch website at [address] directly, by a code confirmed on it. */
    fun pairWithAddress(address: String, onCode: (PairingCode) -> Unit, completion: (PairingResult?, String?) -> Unit): FetchRequest =
        run(completion) { pairingResult(account.pairWithAddress(address, steps(onCode))).also { newSession() } }

    /** Signs out of the website. Profiles, their addons and progress stay on this Apple TV. */
    fun signOut() {
        account.signOut()
        newSession()
    }

    // --- Trakt ---

    /** This build can connect Trakt (it was built with a Trakt client id). */
    val traktAvailable: Boolean get() = trakt.available

    /** The Trakt account the open profile is connected to; null when it isn't. */
    fun traktAccount(): TrackerAccountSummary? = accountOf(trakt)

    /**
     * Connects the open profile to Trakt: [onCode] gets the code to enter at trakt.tv/activate,
     * then [completion] the account once it was entered. Cancel the request to stop waiting.
     */
    fun signInToTrakt(onCode: (TrackerCode) -> Unit, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest =
        signIn(traktSync, onCode, completion)

    /**
     * Disconnects the open profile from Trakt: its Trakt resume points leave Continue Watching
     * (unless another source still fills it with them), and the tokens are revoked.
     */
    fun signOutOfTrakt() {
        traktShelf.clear()
        signOut(traktSync)
    }

    // --- MDBList ratings ---

    /** The open profile's MDBList settings (synced from the website) with its synced API key; off while unpaired. */
    private fun mdbListSettings(): MDBListSettings =
        syncedJson()?.let { mdbListSettingsFromSynced(it, providerKey(FetchProviderKeys.MDBLIST).orEmpty()) } ?: MDBListSettings()

    /**
     * MDBList's ratings for [id], as the title page shows them: the providers the profile shows,
     * in its order (Settings › MDBList on the website or TV). None when MDBList ratings are off,
     * the profile has no MDBList key, the title has no IMDb id, or MDBList can't be reached.
     */
    /**
     * Home's hero shows MDBList's ratings too (the synced `mdblist_show_on_hero`, off by default),
     * as the Android TV's does; [ratings] still gives none when they're off or there's no key.
     */
    val mdbListRatingsOnHero: Boolean get() = mdbListSettings().showOnHero

    fun ratings(type: String, id: String, completion: (List<RatingBadge>?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = mdbListSettings()
        if (!settings.enabled || settings.apiKey.isBlank() || !settings.hasEnabledProviders()) return@run emptyList()
        val imdb = imdbOf(id) ?: return@run emptyList()
        val mediaType = MdbListRatingsLookup.normalizeMediaType(type)
        val key = "$mediaType:$imdb"
        val ratings = ratingsRead[key] ?: try {
            mdbListRatings.ratings(mediaType, listOf(imdb), MdbListAuth.ApiKey(settings.apiKey))[imdb] ?: MDBListRatings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Asked again the next time the page opens.
            return@run emptyList()
        }
        ratingsRead[key] = ratings
        settings.enabledRatingOrder().mapNotNull { provider ->
            ratings.valueOf(provider)?.let { RatingBadge(provider, mdbListProviderLabel(provider), formatMdbListRating(provider, it), ratings.statusOf(provider)) }
        }
    }

    // --- Simkl ---

    /** This build can connect Simkl (it was built with a Simkl client id). */
    val simklAvailable: Boolean get() = simkl.available

    /** The Simkl account the open profile is connected to; null when it isn't. */
    fun simklAccount(): TrackerAccountSummary? = accountOf(simkl)

    /**
     * Connects the open profile to Simkl: [onCode] gets the PIN to enter at simkl.com/pin, then
     * [completion] the account once it was entered. Cancel the request to stop waiting.
     */
    fun signInToSimkl(onCode: (TrackerCode) -> Unit, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest =
        signIn(simklSync, onCode, completion)

    /**
     * Disconnects the open profile from Simkl: its Simkl resume points leave Continue Watching
     * (unless another source still fills it with them). Simkl has nothing to revoke.
     */
    fun signOutOfSimkl() {
        simklShelf.clear()
        signOut(simklSync)
    }

    /** The open profile's Simkl lists, by status, as last read. */
    private val simklShelf = ShelfKeeper(scope, simkl, now, { currentSlot }, { profileGeneration }) { tokens ->
        SimklShelf(simkl.client.statusLists(tokens))
    }

    /** Which of Simkl's lists [id] is on, and the lists it can be moved to (titles with an IMDb id only). */
    fun simklPlacement(type: String, id: String, completion: (SimklPlacement?, String?) -> Unit): FetchRequest = run(completion) {
        val imdb = imdbOf(id) ?: error(SIMKL_NO_IMDB)
        simklShelf.require().placement(setOf(id, imdb), type)
    }

    /**
     * Moves [id] to Simkl's list [status] (one of [SimklStatuses]), or takes it off Simkl's lists
     * ([status] ""), which Simkl does by clearing its watch history and rating there too, so the
     * app asks first. Says where it is now.
     */
    fun setSimklStatus(type: String, id: String, name: String, status: String, completion: (SimklPlacement?, String?) -> Unit): FetchRequest =
        run(completion) {
            val imdb = imdbOf(id) ?: error(SIMKL_NO_IMDB)
            require(status.isEmpty() || status in SimklStatuses.destinations(type)) { "Simkl can't move this title to $status" }
            val kind = if (type == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES
            val year = metas[id]?.releaseInfo?.take(4)?.toIntOrNull()
            val tracked = TrackedItem(imdb, kind, title = name, year = year)
            val listed = RemoteListItem(imdb, kind, name, year, now())
            val ids = setOf(id, imdb)
            simklShelf.edit({ tokens ->
                if (status.isEmpty()) simkl.client.setWatchlisted(tokens, tracked, on = false) else simkl.client.setStatus(tokens, tracked, status)
                true
            }, SIMKL_NO_IMDB) { it.withStatus(listed, ids, status.ifEmpty { null }) }.placement(ids, type)
        }

    private fun accountOf(link: AccountLink<*>): TrackerAccountSummary? =
        link.account(currentSlot)?.let { TrackerAccountSummary(it.userName) }

    private fun signIn(sync: TrackerSync, onCode: (TrackerCode) -> Unit, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest =
        run(completion) {
            val slot = currentSlot
            val signedIn = sync.link.signIn(slot) { code -> onCode(TrackerCode(code.userCode, code.verificationUrl, code.expiresInSec)) }
            // Continue Watching takes the service in at the next refresh, not minutes later.
            if (slot == currentSlot) sync.pulledAt = 0L
            TrackerAccountSummary(signedIn.userName)
        }

    private fun signOut(sync: TrackerSync) {
        val link = sync.link
        val tokens = link.signOut(currentSlot) ?: return
        followSource(trackingOptions())
        scope.launch { quietly { link.revoke(tokens) } }
    }

    // --- AniList: a scrobble target ---

    /** This build can connect AniList (it was built with an AniList client id). */
    val aniListAvailable: Boolean get() = aniList.available

    /** Where the viewer signs in to AniList on their phone; AniList then shows a token to copy. */
    val aniListSignInUrl: String get() = aniList.authorizeUrl

    /** The AniList account the open profile is connected to; null when it isn't (or its token ran out). */
    fun aniListAccount(): TrackerAccountSummary? = accountOf(aniList)

    /**
     * Connects the open profile to AniList with [token], copied from AniList's page after signing
     * in at [aniListSignInUrl]. Completes with the account, or a message when AniList refuses it.
     */
    fun connectAniList(token: String, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val signedIn = try {
            aniList.signInWithToken(currentSlot, token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // AniList refused it: most often a token copied in part.
            if (e.message?.startsWith("AniList didn't accept") == true) error(ANILIST_REFUSED) else throw e
        }
        TrackerAccountSummary(signedIn.userName)
    }

    /** Disconnects the open profile from AniList: what it watches stops updating the list. */
    fun signOutOfAniList() {
        aniList.signOut(currentSlot)
    }

    // --- MyAnimeList: a scrobble target ---

    /** This build can connect MyAnimeList (it was built with a MyAnimeList client id). */
    val malAvailable: Boolean get() = mal.available

    /**
     * Where the viewer signs in to MyAnimeList on their phone, for the QR code: the same address
     * for twenty minutes while its code is awaited, then a new sign-in.
     */
    fun malSignInUrl(): String = mal.signInUrl()

    /** The MyAnimeList account the open profile is connected to; null when it isn't. */
    fun malAccount(): TrackerAccountSummary? = accountOf(mal)

    /**
     * Connects the open profile to MyAnimeList with [code], copied from the callback page after
     * approving the sign-in [malSignInUrl] began (or that page's whole address).
     */
    fun connectMal(code: String, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest = run(completion) {
        TrackerAccountSummary(mal.signInWithCode(currentSlot, code).userName)
    }

    /** Disconnects the open profile from MyAnimeList: what it watches stops updating the list. */
    fun signOutOfMal() {
        mal.signOut(currentSlot)
    }

    // --- AniList and MyAnimeList: importing a list ---

    /**
     * Takes the open profile's AniList lists in as watched marks on this Apple TV, as the Android
     * TV's import does: an entry at episode 7 marks episodes 1 to 7 of its anime (by its
     * MyAnimeList id, as anime catalogs know it). Marks are only added. They stay on this Apple
     * TV: the website, Trakt, Simkl and MDBList aren't sent them.
     */
    fun importAniList(completion: (AnimeImportSummary?, String?) -> Unit): FetchRequest = run(completion) {
        importAnime(aniList.service) { slot -> aniList.watchedList(slot) }
    }

    /** As [importAniList], from the open profile's MyAnimeList list. */
    fun importMal(completion: (AnimeImportSummary?, String?) -> Unit): FetchRequest = run(completion) {
        importAnime(mal.service) { slot -> mal.watchedList(slot) }
    }

    private suspend fun importAnime(service: String, read: suspend (slot: Int) -> List<String>?): AnimeImportSummary {
        val generation = profileGeneration
        val ids = read(currentSlot) ?: error("Connect $service first.")
        // Another profile opened while the list was read: these marks aren't its.
        if (generation != profileGeneration) error(IMPORT_PROFILE_CHANGED)
        val before = progress.watched.toSet()
        update(WatchHistory.mergeRemote(progress, emptyList(), ids.toSet()))
        return AnimeImportSummary(added = ids.count { it !in before }, total = ids.size)
    }

    // --- MDBList: the account's watchlist and lists ---

    /** This build can connect an MDBList account (it was built with an MDBList client id). */
    val mdbListAvailable: Boolean get() = mdbList.available

    /** The MDBList account the open profile is connected to; null when it isn't. */
    fun mdbListAccount(): TrackerAccountSummary? = accountOf(mdbList)

    /**
     * Connects the open profile to MDBList: [onCode] gets the code to enter at mdblist.com, then
     * [completion] the account once it was entered. Cancel the request to stop waiting.
     */
    fun signInToMdbList(onCode: (TrackerCode) -> Unit, completion: (TrackerAccountSummary?, String?) -> Unit): FetchRequest =
        signIn(mdbListSync, onCode, completion)

    /**
     * Disconnects the open profile from MDBList: its rows leave Home, and its resume points leave
     * Continue Watching (unless another source still fills it with them). The sign-in is revoked
     * at MDBList.
     */
    fun signOutOfMdbList() {
        mdbListShelf.clear()
        signOut(mdbListSync)
    }

    /** The open profile's MDBList watchlist and lists, as last read. */
    private val mdbListShelf = ShelfKeeper(scope, mdbList, now, { currentSlot }, { profileGeneration }) { tokens ->
        mdbList.call(tokens) { auth ->
            coroutineScope {
                val watchlist = async { mdbList.client.items(MdbListList.WATCHLIST, auth) }
                val own = async { mdbList.client.userLists(auth, null) }
                // Lists mirrored from other services, and those it liked, are extras: without them
                // the watchlist and its own lists still show.
                val external = async { orNone { mdbList.client.externalLists(auth) } }
                val liked = async { orNone { mdbList.client.likedLists(auth, null) } }
                val lists = (own.await() + external.await() + liked.await()).distinctBy { it.key }.take(MAX_MDBLIST_LISTS)
                    .map { list -> async { list to mdbList.client.items(list, auth) } }
                MdbListShelf(watchlist.await(), lists.awaitAll())
            }
        }
    }

    /**
     * Home's MDBList rows: the open profile's watchlist, then each of its lists (its own, those it
     * mirrors from other services and those it liked), with the titles that have an IMDb id (how
     * addons find them). None while it isn't connected. Read at most every five minutes (a read
     * that failed, once a minute); changes made here show at once.
     */
    fun mdbListRows(completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val shelf = mdbListShelf.get(force = false)?.without(hiddenMdbLists()) ?: return@run emptyList()
        allowedRows(buildList {
            mdbListRow("watchlist", "MDBList Watchlist", shelf.watchlist)?.let(::add)
            shelf.lists.forEach { (list, items) -> mdbListRow(list.key, "${list.name} · MDBList", items)?.let(::add) }
        })
    }

    private fun hiddenMdbListsPath(slot: Int) = DeviceProfile.folderOf(slot) + MDBLIST_HIDDEN_FILE

    /** The MDBList lists the open profile keeps out of Fetch, by key; on this Apple TV only, as the Android TV keeps its own. */
    private fun hiddenMdbLists(slot: Int = currentSlot): Set<String> =
        files.read(hiddenMdbListsPath(slot))?.let { text -> runCatching { Json.decodeFromString<List<String>>(text).toSet() }.getOrNull() }.orEmpty()

    /** The connected account's lists, each saying whether it shows here (all do until hidden). The watchlist always shows, so it isn't one. */
    fun mdbListLibraryLists(completion: (List<MdbListLibraryListSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val hidden = hiddenMdbLists()
        mdbListShelf.require().lists.map { (list, _) -> MdbListLibraryListSummary(list.key, list.name, list.key !in hidden) }
    }

    /** Shows the MDBList list [key] on Home, in the Library and on titles' list buttons, or keeps it out of them. */
    fun setMdbListLibraryListShown(key: String, shown: Boolean) {
        val hidden = hiddenMdbLists()
        files.write(hiddenMdbListsPath(currentSlot), Json.encodeToString((if (shown) hidden - key else hidden + key).toList()))
    }

    /** Whether [id] is on the open profile's MDBList watchlist and each of its own static lists. */
    fun mdbListMembership(type: String, id: String, completion: (ListMembership?, String?) -> Unit): FetchRequest = run(completion) {
        mdbListShelf.require().without(hiddenMdbLists()).membership(mdbListItem(type, id, null))
    }

    /** Adds [id] to the open profile's MDBList watchlist, or takes it off ([on] false). */
    fun setMdbListWatchlisted(type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) {
            val item = mdbListItem(type, id, name)
            mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.setMember(MdbListList.WATCHLIST, item, on, auth) }; true }, MDBLIST_UNKNOWN_TITLE) {
                it.withWatchlisted(item, on)
            }.without(hiddenMdbLists()).membership(item)
        }

    /** Adds [id] to the profile's MDBList list [listId] (one of its own static lists), or takes it off ([on] false). */
    fun setMdbListListed(listId: Long, type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) {
            val item = mdbListItem(type, id, name)
            val list = mdbListShelf.require().list(listId) ?: error("That MDBList list can't be changed from here")
            mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.setMember(list, item, on, auth) }; true }, MDBLIST_UNKNOWN_TITLE) {
                it.withListed(listId, item, on)
            }.without(hiddenMdbLists()).membership(item)
        }

    private suspend fun <T> orNone(block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private fun mdbListItem(type: String, id: String, name: String?): MdbListItem {
        val imdb = imdbOf(id) ?: error(MDBLIST_NO_IMDB)
        val year = metas[id]?.releaseInfo?.take(4)?.toIntOrNull()
        return MdbListItem(if (type == "movie") "movie" else "show", imdb = imdb, title = name, year = year, listedAt = now())
    }

    private fun mdbListRow(id: String, title: String, items: List<MdbListItem>): CatalogRow? {
        val titles = items.mapNotNull { item ->
            val imdb = item.imdb ?: return@mapNotNull null
            MetaSummary(imdb, if (item.type == "movie") "movie" else "series", item.title ?: "", item.poster ?: metahubPoster(imdb), item.year?.toString())
        }
        if (titles.isEmpty()) return null
        return CatalogRow(catalog = CatalogSummary("mdblist", "", id, title), title = title, items = titles)
    }

    // --- Trakt: watchlist, lists, comments and More like this ---

    /** The open profile's Trakt watchlist and lists, as last read. */
    private val traktShelf = ShelfKeeper(scope, trakt, now, { currentSlot }, { profileGeneration }) { tokens ->
        coroutineScope {
            val watchlist = async { trakt.client.watchlist(tokens) }
            val lists = trakt.client.lists(tokens).take(MAX_TRAKT_LISTS)
                .map { list -> async { list to trakt.client.listItems(tokens, list.id) } }
            TraktShelf(watchlist.await(), lists.awaitAll())
        }
    }

    /**
     * Home's Trakt rows: the open profile's watchlist, then each of its lists, with the titles
     * that have an IMDb id (how addons find them). None while it isn't connected. Read at most
     * every five minutes (a read that failed, once a minute); changes made here show at once.
     */
    fun traktRows(completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val shelf = traktShelf.get(force = false) ?: return@run emptyList()
        allowedRows(buildList {
            if (shelf.watchlist.isNotEmpty()) add(traktRow("watchlist", "Trakt Watchlist", shelf.watchlist))
            shelf.lists.forEach { (list, items) ->
                if (items.isNotEmpty()) add(traktRow("list:${list.id}", "${list.name} · Trakt", items))
            }
        })
    }

    /** Whether [id] is on the open profile's Trakt watchlist and each of its lists. */
    fun traktMembership(id: String, completion: (ListMembership?, String?) -> Unit): FetchRequest = run(completion) {
        val imdb = imdbOf(id) ?: error(NO_IMDB)
        traktShelf.require().membership(imdb)
    }

    /** Adds [id] to the open profile's Trakt watchlist, or takes it off ([on] false). */
    fun setTraktWatchlisted(type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) {
            val (tracked, item) = traktItem(type, id, name)
            traktShelf.edit({ tokens -> trakt.client.setWatchlisted(tokens, tracked, on) }, TRAKT_UNKNOWN_TITLE) { it.withWatchlisted(item, on) }.membership(item.imdbId)
        }

    /** Adds [id] to the Trakt list [listId], or takes it off ([on] false). */
    fun setTraktListed(listId: Long, type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) {
            val (tracked, item) = traktItem(type, id, name)
            traktShelf.edit({ tokens -> trakt.client.setListed(tokens, listId, tracked, on) }, TRAKT_UNKNOWN_TITLE) { it.withListed(listId, item, on) }.membership(item.imdbId)
        }

    /** Trakt's most liked comments on [id], as the TV shows them; none for a title without an IMDb id. */
    fun traktComments(type: String, id: String, completion: (List<TraktCommentSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        // The profile's synced "Show comments" (`trakt_settings.show_meta_comments`) turned off: none.
        if (!layout().showMetaComments) return@run emptyList()
        val imdb = imdbOf(id)?.takeIf { trakt.available } ?: return@run emptyList()
        trakt.client.comments(null, imdb, isShow = type != "movie").map {
            TraktCommentSummary(it.author, it.text, it.spoiler, it.review, it.likes, it.rating ?: 0, it.createdAt?.take(10))
        }
    }

    /** More like this, from Trakt (titles with an IMDb id only); needs no sign-in, only a build with a client id. */
    fun traktRelated(type: String, id: String, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        parental.filter(traktRelatedOf(type, id), limits()) { it.toRef() }
    }

    private suspend fun traktRelatedOf(type: String, id: String): List<MetaSummary> {
        val imdb = imdbOf(id)?.takeIf { trakt.available } ?: return emptyList()
        return trakt.client.related(null, imdb, isShow = type != "movie")
            .filter { it.id.startsWith("tt") }
            .map { MetaSummary(it.id, if (it.isShow) "series" else "movie", it.title, it.poster ?: metahubPoster(it.id), it.year?.toString()) }
    }

    /**
     * The title page's More like this, from the source the profile chose on the website
     * ([MoreLikeThisChoice]): Trakt (no sign-in needed here), Simkl while connected, or TMDB's
     * recommendations when the profile uses them; Trakt's while unpaired.
     */
    fun moreLikeThis(type: String, id: String, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val synced = syncedJson()
        val tmdb = synced?.let { SyncedTmdbSuggestions.of(it) } ?: SyncedTmdbSuggestions()
        val found = when (moreLikeThisSource()) {
            MoreLikeThisChoice.Source.TRAKT -> traktRelatedOf(type, id)
            MoreLikeThisChoice.Source.SIMKL -> simklRelatedOf(imdbOf(id))
            MoreLikeThisChoice.Source.TMDB -> {
                val kind = if (TmdbCertifications.isSeries(type)) "series" else "movie"
                val tmdbId = tmdbIdOf(id, kind)
                val language = TmdbTrailers.normalizeLanguage(tmdb.language)
                val today = Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
                tmdbId?.let { suggestions.suggestions(it, kind, language, today, minItems = 1)?.items }.orEmpty().map {
                    MetaSummary("tmdb:${it.id}", it.type, it.title, it.poster, it.year?.toString())
                }
            }
            MoreLikeThisChoice.Source.NONE -> emptyList()
        }
        // Without titles not out yet when the profile hides them, with its custom posters for the title page.
        val layout = layout()
        releasedOnly(parental.filter(found.filter { it.id != id }, limits()) { it.toRef() }, layout)
            .map { withCustomPoster(it, CustomPosterScreens.DETAILS, layout) }
    }

    /**
     * Where More like this and the post-play card look for titles ([MoreLikeThisChoice]): the
     * profile's synced choice when that service can answer, else TMDB's recommendations when the
     * profile uses them; Trakt's while unpaired.
     */
    private suspend fun moreLikeThisSource(): MoreLikeThisChoice.Source {
        val synced = syncedJson()
        val tmdb = synced?.let { SyncedTmdbSuggestions.of(it) } ?: SyncedTmdbSuggestions()
        return MoreLikeThisChoice.pick(
            preferred = synced?.let { MoreLikeThisChoice.preference(it) } ?: MoreLikeThisChoice.Source.TRAKT,
            traktReady = trakt.available,
            simklReady = simkl.account(currentSlot) != null,
            tmdbOn = tmdb.enabled && suggestions.isConfigured,
        )
    }

    private suspend fun simklRelatedOf(imdb: String?): List<MetaSummary> =
        imdb?.let { id ->
            simkl.client.related(id).map {
                MetaSummary(it.id, if (it.isMovie) "movie" else "series", it.title, it.poster, it.year?.toString())
            }
        }.orEmpty()

    private fun traktItem(type: String, id: String, name: String): Pair<TrackedItem, RemoteListItem> {
        val imdb = imdbOf(id) ?: error(NO_IMDB)
        val kind = if (type == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES
        val year = metas[id]?.releaseInfo?.take(4)?.toIntOrNull()
        return TrackedItem(imdb, kind, title = name) to RemoteListItem(imdb, kind, name, year, now())
    }

    /** The IMDb id Trakt knows [id] by: its own, or the one its detail page gave. */
    private fun imdbOf(id: String): String? = (metas[id]?.imdbId ?: id).takeIf { it.startsWith("tt") }

    private fun traktRow(id: String, title: String, items: List<RemoteListItem>) = CatalogRow(
        catalog = CatalogSummary("trakt", "", id, title),
        title = title,
        items = items.map {
            MetaSummary(it.imdbId, if (it.type == TrackedItem.TYPE_MOVIE) "movie" else "series", it.title, it.poster ?: metahubPoster(it.imdbId), it.year?.toString())
        }
    )

    private fun metahubPoster(imdb: String) = "https://images.metahub.space/poster/small/$imdb/img"

    /** Paired or signed out: watch state starts afresh, and the profile's website link with it. */
    private fun newSession() {
        // A folder read from the profile's collections needs the website that holds them.
        collectionsBySlot.clear()
        trackers.clear()
        tracker = trackerFor(currentSlot)
        loadedProfileId = account.profile(currentSlot)?.websiteId
    }

    /** The device's profiles, by slot. Without a website, the single profile this device starts with. */
    fun profiles(): List<ProfileSummary> = account.profiles.map { it.toSummary() }

    /** Whether [slot] opens now, without its PIN. */
    fun canOpenProfile(slot: Int): Boolean = account.canOpenWithoutPin(slot)

    /** Checks [pin] for [slot]; once it opens, [openProfile] it. */
    fun unlock(slot: Int, pin: String, completion: (UnlockResultSummary?, String?) -> Unit): FetchRequest = run(completion) {
        account.unlock(slot, pin).toSummary()
    }

    /**
     * Checks the main profile's PIN for a parent's say-so (more screen time): [unlock]'s check,
     * but the main profile still asks for its PIN on the profile picker after.
     */
    fun checkParentPin(pin: String, completion: (UnlockResultSummary?, String?) -> Unit): FetchRequest = run(completion) {
        account.unlock(DeviceProfile.PRIMARY_SLOT, pin, trust = false).toSummary()
    }

    /**
     * Checks [slot]'s own PIN to change one of its settings (Simple): [unlock]'s check, but the
     * profile still asks for its PIN on the profile picker after.
     */
    fun checkProfilePin(slot: Int, pin: String, completion: (UnlockResultSummary?, String?) -> Unit): FetchRequest = run(completion) {
        account.unlock(slot, pin, trust = false).toSummary()
    }

    /**
     * The profile whose PIN lets the open profile's addons sync (#1547): the main profile, when
     * the open one reads its addons and the main profile is locked. Null when none is needed:
     * the list then syncs on its own.
     */
    fun addonsPinProfile(): ProfileSummary? {
        val owner = account.addonsSlot(currentSlot)
        if (owner == currentSlot || !account.isPaired || account.canSyncAddons(currentSlot)) return null
        return account.profile(owner)?.toSummary()
    }

    /**
     * Checks the main profile's PIN so the open profile, which reads its addons, can sync them:
     * the main profile still asks for its PIN on the profile picker after. Then [sync].
     */
    fun unlockAddons(pin: String, completion: (UnlockResultSummary?, String?) -> Unit): FetchRequest = run(completion) {
        account.unlockAddons(currentSlot, pin).toSummary()
    }

    // --- The parent-PIN gate (the Android TV's ParentalGate) ---

    private val parentGate = ParentPinGate(now)

    /**
     * Whether the open profile is behind the parent-PIN gate at all: a kids profile or one with
     * an age limit, when the main profile has a PIN. Settings, addons, phone setup, trackers,
     * signing out and leaving the profile then need that PIN, as on the Android TV.
     */
    fun parentGateApplies(): Boolean {
        val limits = limits()
        val restricted = limits.restriction.isRestricted || limits.rules != null
        return ParentPinGate.guarded(currentSlot, restricted, account.profile(DeviceProfile.PRIMARY_SLOT)?.hasPin == true)
    }

    /** True when an action needs the parent PIN right now: the gate applies and isn't unlocked. */
    fun parentGateNeeded(): Boolean = parentGateApplies() && !parentGate.isUnlocked(currentSlot)

    /** Goes up each time an unlocked gate locks again: guarded screens on show ask again. */
    val parentGateLocks: Int get() = parentGate.locks

    // --- Settings › Media servers › Media server quality ---

    /** The limits offered, in kbps; 0 (Original) is last. */
    val mediaServerQualityOptions: List<Int> get() = ServerQuality.LIMITS_KBPS + 0

    /** The most a media server may send, in kbps; 0 for Original. Used by the sources listed from then on. */
    val mediaServerQualityKbps: Int get() = serverQuality.read() ?: 0

    fun chooseMediaServerQuality(kbps: Int) = serverQuality.write(kbps)

    // --- Settings › Advanced (the Android TV's Advanced page) ---

    /** How long each addon's sources may take, in seconds, as chosen (see [skipSlowAddons]). */
    val addonTimeoutSeconds: Int get() = AddonTimeout.normalized(addonTimeouts.read().timeoutSeconds)

    /** The timeouts offered, in seconds. */
    val addonTimeoutOptions: List<Int> get() = AddonTimeout.TIMEOUT_OPTIONS_SECONDS

    val defaultAddonTimeoutSeconds: Int get() = AddonTimeout.DEFAULT_TIMEOUT_SECONDS

    /** The timeout "Don't wait for slow addons" uses, in seconds. */
    val fastAddonTimeoutSeconds: Int get() = AddonTimeout.FAST_TIMEOUT_SECONDS

    /** "Don't wait for slow addons": give up on an addon after [fastAddonTimeoutSeconds]. */
    val skipSlowAddons: Boolean get() = addonTimeouts.read().skipSlowAddons

    fun chooseAddonTimeout(seconds: Int) = addonTimeouts.write(addonTimeouts.read().withTimeoutSeconds(seconds))

    fun chooseSkipSlowAddons(skip: Boolean) = addonTimeouts.write(addonTimeouts.read().copy(skipSlowAddons = skip))

    /**
     * Clear Continue Watching cache: its TMDB art and the episode lists Next Up was worked out
     * from are looked up again the next time Home loads. Progress and watched titles stay.
     */
    fun clearContinueWatchingCache() {
        continueWatchingArt.clear()
        airingChecked.clear()
        showEpisodes.clear()
    }

    // --- Profile editor (the Android TV's Manage profiles; signed in only) ---

    /** [slot]'s profile for the editor; null when there is none or this Apple TV isn't signed in. */
    fun profileEditor(slot: Int): ProfileEditorSummary? =
        account.profile(slot)?.takeIf { account.isPaired }?.let { ProfileEditorSummary.of(it, isOpen = it.slot == currentSlot) }

    /** A new profile in the first free slot, with the first colour no profile has; null when all are taken or unpaired. */
    fun blankProfileEditor(): ProfileEditorSummary? {
        if (!account.isPaired) return null
        val slot = account.freeProfileSlot() ?: return null
        val used = account.profiles.mapNotNull { it.avatarColorHex?.uppercase() }.toSet()
        val color = PROFILE_AVATAR_COLORS.firstOrNull { it.uppercase() !in used }
            ?: PROFILE_AVATAR_COLORS[account.profiles.size % PROFILE_AVATAR_COLORS.size]
        return ProfileEditorSummary(
            slot = slot, isNew = true, isPrimary = false, isOpen = false, hasPin = false, name = "",
            avatarColorHex = color, usesPrimaryAddons = false, isKidsProfile = false, maxRating = null,
            allowUnrated = true, dailyMinutes = 0, bedtimeStartMinute = -1, hardStop = false
        )
    }

    /** The colours a profile can pick, as on the Android TV and the website. */
    val profileAvatarColors: List<String> get() = PROFILE_AVATAR_COLORS

    /** Age limits offered, strictest first (`CertificationLevel` names); "No limit" is null, not listed. */
    val profileRatingChoices: List<String> get() = ProfileEdit.RATING_CHOICES.filterNotNull()

    /** Daily screen time offered, in minutes; "No limit" (0) isn't listed. */
    val profileDailyMinuteChoices: List<Int> get() = ProfileEdit.DAILY_MINUTE_CHOICES.filterNotNull()

    /** Bedtime starts offered, in minutes after midnight; none (-1) isn't listed. Bedtime ends at 7:00. */
    val profileBedtimeChoices: List<Int> get() = ProfileEdit.BEDTIME_START_CHOICES.filterNotNull()

    /** What turning kids mode on sets the age limit to (the kids preset). */
    val kidsPresetRating: String get() = ProfileEdit.KIDS_MAX_RATING

    /**
     * Saves the editor's profile to the website, the open profile asking. Answers a
     * `ProfileChange` name: SAVED, PIN_NEEDED, NEEDS_GROWN_UP, LAST_GROWN_UP, SLOT_CHANGED, FAILED.
     */
    fun saveProfile(
        slot: Int, name: String, avatarColorHex: String?, usesPrimaryAddons: Boolean, isKidsProfile: Boolean,
        maxRating: String?, allowUnrated: Boolean, dailyMinutes: Int, bedtimeStartMinute: Int, hardStop: Boolean, approvedTitlesOnly: Boolean,
        completion: (String?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val edit = ProfileEdit(
            name = name,
            avatarColorHex = avatarColorHex,
            usesPrimaryAddons = usesPrimaryAddons && slot != DeviceProfile.PRIMARY_SLOT,
            isKidsProfile = isKidsProfile,
            maxRating = maxRating?.takeIf { it in ProfileEdit.RATING_CHOICES },
            allowUnrated = allowUnrated,
            dailyMinutes = dailyMinutes.takeIf { it > 0 },
            bedtimeStartMinute = bedtimeStartMinute.takeIf { it >= 0 },
            hardStop = hardStop,
            approvedTitlesOnly = approvedTitlesOnly
        )
        account.saveProfile(slot, edit, currentSlot).name
    }

    /**
     * Deletes [slot]'s profile, with [currentPin] when it has a PIN not entered here. Never the
     * main profile or the open one. Answers a `ProfileChange` name, as [saveProfile].
     */
    fun deleteProfile(slot: Int, currentPin: String?, completion: (String?, String?) -> Unit): FetchRequest = run(completion) {
        require(slot != DeviceProfile.PRIMARY_SLOT && slot != currentSlot) { "This profile can't be deleted here" }
        account.deleteProfile(slot, currentPin).name
    }

    /** Sets [slot]'s PIN, or with null removes it; [currentPin] when it has one. Answers a `ProfileChange` name. */
    fun setProfilePin(slot: Int, pin: String?, currentPin: String?, completion: (String?, String?) -> Unit): FetchRequest = run(completion) {
        account.setProfilePin(slot, pin, currentPin).name
    }

    /**
     * Whether another profile's viewing activity, or a change to a profile with limits, asks for
     * the main profile's PIN first, as on the Android TV: when that one has a PIN, isn't the open
     * profile (its PIN opened it), and wasn't just asked for by the gate in front of Settings.
     */
    fun profilePagesNeedParentPin(): Boolean =
        currentSlot != DeviceProfile.PRIMARY_SLOT && !parentGateApplies() && account.profile(DeviceProfile.PRIMARY_SLOT)?.hasPin == true

    /**
     * "Copy settings": [from]'s synced settings into [to]'s on the website, once, and with
     * [missingKeys] the API keys [to] has none of. Answers a `ProfileChange` name, as [saveProfile].
     */
    fun applyProfileSettings(from: Int, to: Int, missingKeys: Boolean, completion: (String?, String?) -> Unit): FetchRequest = run(completion) {
        account.copySettings(from, to, missingKeys).name
    }

    /**
     * What [slot]'s profile finished and stopped part way through, newest first, as the Android
     * TV's Viewing activity: from the website, with what was played here and isn't there yet.
     */
    fun viewingActivity(slot: Int, completion: (ViewingActivityResult?, String?) -> Unit): FetchRequest = run(completion) {
        val (change, remote) = account.viewingActivity(slot)
        val rows = if (remote == null) emptyList() else {
            val here = progressStoreFor(slot).load().entries.filterNot { it.upNext }.map { it.toWatchProgress().copy(progressPercent = it.remotePercent) }
            viewingActivityOf(remote.watchedItems, remote.progress + here).map(ViewingActivityRow::of)
        }
        ViewingActivityResult(change.name, rows)
    }

    /** The titles approved for [slot]'s kids profile whatever their rating, for its limits page. */
    fun approvedTitlesOf(slot: Int): List<MetaSummary> = approvedSummaries(account.profile(slot)?.takeIf { it.isKidsProfile }?.kidsRules)

    /**
     * The kids profiles a parent can approve the title [id] for, from its poster's menu, and
     * whether it is; empty unless the main profile is open on a paired Apple TV, as the Android
     * TV's "Parental limits for this title". Approvals are a kids profile's rules, so a grown-up's
     * profile with an age limit isn't listed.
     */
    fun titleApprovals(id: String): List<TitleApprovalSummary> {
        if (!account.isPaired || currentSlot != DeviceProfile.PRIMARY_SLOT) return emptyList()
        return account.profiles.filter { it.isKidsProfile && !it.isPrimary }
            .map { TitleApprovalSummary(it.slot, it.name, it.kidsRules?.isApproved(listOf(id)) == true) }
    }

    /** Approves a title for [slot]'s kids profile, or not any more. Answers a `ProfileChange` name, as [saveProfile]. */
    fun setTitleApproved(
        slot: Int, id: String, type: String, name: String, poster: String?, background: String?, approved: Boolean,
        completion: (String?, String?) -> Unit
    ): FetchRequest = run(completion) {
        // A cast page's title is known by TMDB's id only; its IMDb one is what most addons list it by.
        val imdb = attempt { tmdbImdbId(type, id) }
        fun web(url: String?) = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val title = ApprovedTitle(listOfNotNull(id, imdb), type, name, web(poster), web(background))
        account.setTitleApproved(slot, title, approved, currentSlot).name
    }

    /** The main profile, whose PIN the gate asks for. */
    fun parentGateProfile(): ProfileSummary? = account.profile(DeviceProfile.PRIMARY_SLOT)?.toSummary()

    /**
     * Checks the main profile's PIN for the gate; when right, the gate opens for the open
     * profile (see [ParentPinGate]). The main profile still asks for its PIN on the picker.
     */
    fun unlockParentGate(pin: String, completion: (UnlockResultSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val result = account.unlock(DeviceProfile.PRIMARY_SLOT, pin, trust = false)
        if (result == UnlockResult.Opened && slot == currentSlot) parentGate.markUnlocked(slot)
        result.toSummary()
    }

    /** A one-off guarded action ran (leaving the profile, signing out): the gate locks unless a guarded screen is open. */
    fun parentGateFinishedOneOff() = parentGate.finishedOneOff()

    /** A guarded screen keyed [key] is on show: the unlock lasts while it is. */
    fun openGuardedScreen(key: String) = parentGate.openScreen(key)

    /** A guarded screen closed; the last one to close locks the gate. */
    fun closeGuardedScreen(key: String) = parentGate.closeScreen(key)

    /** Locks the gate: the app left the screen, or another profile opened. */
    fun lockParentGate() = parentGate.lock()

    private fun UnlockResult.toSummary() = when (this) {
        UnlockResult.Opened -> UnlockResultSummary(opened = true, wrongPin = false, retryAfterSeconds = 0, cantCheck = false)
        UnlockResult.WrongPin -> UnlockResultSummary(opened = false, wrongPin = true, retryAfterSeconds = 0, cantCheck = false)
        is UnlockResult.LockedOut -> UnlockResultSummary(opened = false, wrongPin = false, retryAfterSeconds = retryAfterSeconds, cantCheck = false)
        UnlockResult.CantCheck -> UnlockResultSummary(opened = false, wrongPin = false, retryAfterSeconds = 0, cantCheck = true)
    }

    /**
     * Switches to [slot]: its watch progress loads now, its addons on the next [loadAddons].
     * False, and nothing changes, when it needs its PIN first.
     */
    fun openProfile(slot: Int): Boolean {
        val profile = account.profile(slot)
        if (profile == null || !account.canOpenWithoutPin(slot)) return false
        // A parent's unlock never carries over to another profile, or to this one opened again.
        parentGate.lock()
        account.rememberOpened(slot)
        if (slot == currentSlot && profile.websiteId == loadedProfileId) return true
        load(slot)
        return true
    }

    /** Makes [slot]'s profile the loaded one: its progress now, its addons on the next [loadAddons]. */
    private fun load(slot: Int) {
        currentSlot = slot
        loadedProfileId = account.profile(slot)?.websiteId
        profileGeneration++
        installed.clear()
        installedUrls.clear()
        metas.clear()
        liveRecordings = emptyMap()
        liveRecordingsGeneration = null
        // Another profile has its own sources, favourites and genres: what Live TV listed or read
        // for this one isn't handed to it. Which ids are channels stays: that belongs to the channel.
        liveChannels.clear()
        liveChannelGenres.clear()
        liveProgrammes.clear()
        serverGuideReads.values.forEach { it.cancel() }
        serverGuideReads.clear()
        progressStore = progressStoreFor(slot)
        progress = progressStore.load()
        devicePositions = devicePositionStoreFor(slot)
        airingChecked.clear()
        showEpisodes.clear()
        hiddenBySlot.clear()
        hiddenPending.clear()
        queueBySlot.clear()
        queuePending.clear()
        homeFilterBySlot.clear()
        syncs.forEach { it.pulledAt = 0L }
        traktShelf.clear()
        simklShelf.clear()
        mdbListShelf.clear()
        sourceApplied = false
        tracker = trackerFor(slot)
        liveServers = null
        liveNowLook = null
        traktNumberings.clear()
        // Its writes still waiting go at the next refresh.
        outbox.dueNow(slot)
    }

    /**
     * Brings the device in step with the website: profiles, then the open profile's addons, Home
     * layout and synced settings, then tells the website how it went. Does nothing while unpaired.
     * [appVersion] is shown on the website's device list.
     */
    fun sync(appVersion: String, completion: (SyncSummary?, String?) -> Unit): FetchRequest = run(completion) {
        if (!account.isPaired) return@run SyncSummary(profilesChanged = false, addonsChanged = false, homeChanged = false, profileGone = false)
        val slot = currentSlot
        val generation = profileGeneration
        var addonsChanged = false
        // The website profile the request in flight speaks for: a PIN refusal forgets only that
        // one, even if the slot reads another profile's addons by the time it answers.
        var asking: String? = loadedProfileId
        // Another profile opened while this sync was out: what it found is about the one that
        // left, so it neither sends the open one to the picker nor reloads its addons.
        val overtaken = { profilesChanged: Boolean -> SyncSummary(profilesChanged = profilesChanged, addonsChanged = false, homeChanged = false, profileGone = false) }
        try {
            val before = account.profiles
            val ownerBefore = account.addonsSlot(slot)
            val after = account.refreshProfiles()
            if (generation != profileGeneration) return@run overtaken(before != after)
            val profile = account.profile(slot)
            if (profile == null || !account.canOpenWithoutPin(slot) || (loadedProfileId != null && profile.websiteId != loadedProfileId)) {
                // Gone, locked, or another website profile has its slot now: nothing of the
                // old one stays loaded, and the picker chooses again.
                if (profile?.websiteId != loadedProfileId) load(slot)
                return@run SyncSummary(profilesChanged = true, addonsChanged = false, homeChanged = false, profileGone = true)
            }
            loadedProfileId = profile.websiteId
            asking = profile.websiteId
            val owner = account.addonsSlot(slot)
            // Now reading another profile's list (or its own again): the list shown changes
            // even when neither file did.
            addonsChanged = owner != ownerBefore
            // A profile that reads the primary's addons while the primary is locked keeps the
            // list held here: the website shows it only with the primary's PIN, which the app
            // asks for ([unlockAddons]) when this says so.
            var addonsNeedPin = false
            if (account.canSyncAddons(slot)) {
                asking = account.profile(owner)?.websiteId
                try {
                    addonsChanged = account.syncAddons(slot) || addonsChanged
                } catch (e: FetchWebsiteException) {
                    if (!e.isProfileLocked || owner == slot || generation != profileGeneration) throw e
                    // The primary's PIN changed or its token was revoked: it needs the PIN again,
                    // but the profile open here isn't locked, so it stays open with its list.
                    account.forgetProfileAccess(setOfNotNull(asking))
                    addonsNeedPin = true
                }
            } else {
                addonsNeedPin = true
            }
            asking = profile.websiteId
            val homeChanged = account.pullLayoutAndSettings(slot)
            if (generation != profileGeneration) return@run overtaken(before != after)
            // The pins of a profile using the main one's addons are the main profile's ([pinSlot]).
            if (pinSlot(slot) != slot) quietly { account.pullLayoutAndSettings(pinSlot(slot)) }
            if (generation != profileGeneration) return@run overtaken(before != after)
            sendLiveTvChanges(slot)
            if (generation != profileGeneration) return@run overtaken(before != after)
            // The API keys other devices typed (MDBList's): a website without them, or one that
            // fails here, doesn't fail the sync.
            quietly { account.pullProviderKeys(slot) }
            if (generation != profileGeneration) return@run overtaken(before != after)
            account.report(appVersion, slot, null)
            SyncSummary(
                profilesChanged = before != after,
                addonsChanged = addonsChanged,
                homeChanged = homeChanged,
                profileGone = false,
                addonsNeedPin = addonsNeedPin
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchWebsiteException) {
            if (generation != profileGeneration) return@run overtaken(false)
            if (e.isProfileLocked) {
                // The profile's PIN was changed or its token revoked: it needs the PIN again.
                account.forgetProfileAccess(setOfNotNull(asking))
                return@run SyncSummary(profilesChanged = false, addonsChanged = addonsChanged, homeChanged = false, profileGone = true)
            }
            account.report(appVersion, slot, e)
            failed(addonsChanged, e)
        } catch (e: Exception) {
            account.report(appVersion, slot, e)
            failed(addonsChanged, e)
        }
    }

    /**
     * Takes the addon addresses an earlier build kept in the app's settings, once: they become
     * the primary profile's list, unless it has one already. Just Cinemeta, the starter list, is
     * not a choice made here, so a website's list replaces it.
     */
    fun adoptAddonLinks(links: List<String>): Boolean {
        if (files.read(DeviceAccount.ADDONS) != null) return true
        val list = links.map { DeviceAddon(it) }
        if (list.map { it.manifestUrl } == listOf(FetchDefaults.cinemetaManifest)) {
            account.seedAddons(DeviceProfile.PRIMARY_SLOT, list)
        } else {
            // An empty list too: every addon was removed, which Cinemeta mustn't undo.
            account.adoptAddons(DeviceProfile.PRIMARY_SLOT, list)
        }
        // Kept only once it is on disk: until then the app holds on to the old links.
        return files.read(DeviceAccount.ADDONS) != null
    }

    /** A sync that failed after the addon list changed still says so, so the app loads the new list. */
    private fun failed(addonsChanged: Boolean, e: Exception): SyncSummary {
        if (!addonsChanged) throw e
        return SyncSummary(profilesChanged = false, addonsChanged = true, homeChanged = false, profileGone = false, error = e.message ?: "Sync failed")
    }

    private fun steps(onCode: (PairingCode) -> Unit): (PairingStep) -> Unit {
        var last: PairingCode? = null
        return { step -> step.toCode(now(), last).also { last = it }.let(onCode) }
    }

    private fun pairingResult(outcome: PairingOutcome): PairingResult = when (outcome) {
        is PairingOutcome.Paired -> PairingResult(paired = true, deviceName = outcome.deviceName, expired = false, hubUnavailable = false, message = null)
        PairingOutcome.Expired -> PairingResult(paired = false, deviceName = null, expired = true, hubUnavailable = false, message = "The code expired.")
        PairingOutcome.Refused -> PairingResult(paired = false, deviceName = null, expired = false, hubUnavailable = false, message = null, refused = true)
        is PairingOutcome.Failed -> PairingResult(paired = false, deviceName = null, expired = false, hubUnavailable = outcome.hubUnavailable, message = outcome.message)
    }

    private fun devicePositionStoreFor(slot: Int) = DevicePositionStore(files, DeviceProfile.folderOf(slot) + DEVICE_POSITIONS_FILE)

    private fun progressStoreFor(slot: Int) = ProgressStore(files, DeviceProfile.folderOf(slot) + DeviceAccount.PROGRESS)

    private fun trackerFor(slot: Int): WebsiteWatchTracker =
        trackers.getOrPut(slot to account.profile(slot)?.websiteId) { WebsiteWatchTracker(account, slot, scope, now, readLists = false) }

    // --- Addons ---

    /**
     * Loads the current profile's addons (Cinemeta on a fresh install), each manifest fetched
     * at once. An addon that is down or switched off on the website stays in the list but isn't
     * loaded; it is tried again next time.
     */
    fun loadAddons(completion: (List<AddonSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        var summaries: List<AddonSummary>? = null
        // A change to the list (an install, say) while manifests load: load the list as it is now.
        repeat(MAX_LOAD_ATTEMPTS) { if (summaries == null) summaries = loadAddonsOnce() }
        summaries ?: installed.values.map { it.toSummary(manifestUrl = installedUrls.getValue(it.id)) }
    }

    /** The profile's addons, loaded; null when the list changed meanwhile. */
    private suspend fun loadAddonsOnce(): List<AddonSummary>? {
        val slot = currentSlot
        val generation = profileGeneration
        val revision = addonsRevision
        account.seedAddons(slot, listOf(DeviceAddon(FetchDefaults.cinemetaManifest)))
        val list = account.addons(slot).filter { it.enabled }
        val loaded = coroutineScope {
            list.map { entry ->
                async {
                    try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) { addons.fetchAddon(entry.manifestUrl) }?.let { entry to it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        // Another profile opened meanwhile: its own load fills the lists, not this one.
        if (generation != profileGeneration) error("Another profile was opened")
        if (revision != addonsRevision) return null
        installed.clear()
        installedUrls.clear()
        loaded.forEach { (entry, addon) ->
            if (addon.id !in installed) {
                installed[addon.id] = addon
                installedUrls[addon.id] = entry.manifestUrl
            }
            knownNames[DeviceAccount.addonKey(entry.manifestUrl)] = addon.displayName
        }
        return installed.values.map { it.toSummary(manifestUrl = installedUrls.getValue(it.id)) }
    }

    /** Fetches the manifest at [link] (`https://…` or `stremio://…`) and adds the addon to the profile's list. */
    fun install(link: String, completion: (AddonSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val generation = profileGeneration
        val addon = addons.fetchAddon(link)
        // Installed into the profile it was asked for in, or not at all.
        if (generation != profileGeneration) error("Another profile was opened; install it there again")
        val url = AddonUrls.manifest(addon.baseUrl)
        installed[addon.id] = addon
        installedUrls[addon.id] = url
        val key = DeviceAccount.addonKey(url)
        knownNames[key] = addon.displayName
        val list = account.addons(currentSlot)
        val next = when {
            list.none { DeviceAccount.addonKey(it.manifestUrl) == key } -> list + DeviceAddon(url, enabled = true, name = addon.displayName)
            // In the list but switched off (on the website, say): installing it again switches it on.
            else -> list.map { if (DeviceAccount.addonKey(it.manifestUrl) == key) it.copy(enabled = true) else it }
        }
        setAddons(next)
        addon.toSummary(manifestUrl = url)
    }

    /** The page where [addonId] is set up (its `/configure`), when the addon has one; null otherwise. */
    fun addonConfigureUrl(addonId: String): String? =
        installed[addonId]?.takeIf { it.isConfigurable }?.let { com.fetch.tv.core.addon.addonConfigureUrl(it.baseUrl) }

    /**
     * Installs [link] in place of [addonId], as the Android TV's Configure does with the link
     * a phone sends back: the new addon takes the old one's place in the list (and the
     * website's), and the old one goes. Fails, changing nothing, when the link doesn't load.
     */
    fun replaceAddon(addonId: String, link: String, completion: (AddonSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val generation = profileGeneration
        val addon = addons.fetchAddon(link)
        if (generation != profileGeneration) error("Another profile was opened; configure it there again")
        val url = AddonUrls.manifest(addon.baseUrl)
        val oldUrl = installedUrls[addonId]
        val oldKey = oldUrl?.let(DeviceAccount::addonKey)
        val newKey = DeviceAccount.addonKey(url)
        knownNames[newKey] = addon.displayName
        val entry = DeviceAddon(url, enabled = true, name = addon.displayName)
        val list = account.addons(currentSlot)
        val next = if (oldKey == null || list.none { DeviceAccount.addonKey(it.manifestUrl) == oldKey }) {
            list.filter { DeviceAccount.addonKey(it.manifestUrl) != newKey } + entry
        } else {
            list.filter { DeviceAccount.addonKey(it.manifestUrl) != newKey || newKey == oldKey }
                .map { if (DeviceAccount.addonKey(it.manifestUrl) == oldKey) entry else it }
        }
        // In the old one's place among the loaded addons too, so the order holds until the next load.
        val ordered = installed.entries.map { (id, loaded) -> if (id == addonId) addon.id to addon else id to loaded }
            .distinctBy { it.first }
        installed.clear()
        ordered.forEach { (id, loaded) -> installed[id] = loaded }
        installedUrls.remove(addonId)
        if (addon.id !in installed) installed[addon.id] = addon
        installedUrls[addon.id] = url
        setAddons(next)
        addon.toSummary(manifestUrl = url)
    }

    private fun setAddons(list: List<DeviceAddon>) {
        addonsRevision++
        account.setAddons(currentSlot, list)
    }

    /** Takes an addon off the profile's list. */
    fun uninstall(addonId: String) {
        installed.remove(addonId)
        val url = installedUrls.remove(addonId) ?: return
        val key = DeviceAccount.addonKey(url)
        setAddons(account.addons(currentSlot).filter { DeviceAccount.addonKey(it.manifestUrl) != key })
    }

    /**
     * Puts the loaded addons in the order of [addonIds]; the order meta and sources use. Addons
     * in the list that didn't load keep their places.
     */
    fun reorder(addonIds: List<String>) {
        val ordered = addonIds.mapNotNull { id -> installed[id]?.let { id to it } } +
            installed.filterKeys { it !in addonIds }.toList()
        installed.clear()
        ordered.forEach { (id, addon) -> installed[id] = addon }

        val orderedKeys = ordered.mapNotNull { (id, _) -> installedUrls[id]?.let(DeviceAccount::addonKey) }
        val keySet = orderedKeys.toSet()
        val current = account.addons(currentSlot)
        val byKey = current.associateBy { DeviceAccount.addonKey(it.manifestUrl) }
        var next = 0
        setAddons(
            current.map { entry ->
                if (DeviceAccount.addonKey(entry.manifestUrl) in keySet && next < orderedKeys.size) byKey[orderedKeys[next++]] ?: entry else entry
            }
        )
    }

    /**
     * The profile's addons that are switched off (here, on the Android TV or on the website):
     * kept in its list, in their places, but not loaded, as the Android TV's addon switch.
     */
    fun disabledAddons(): List<DisabledAddonSummary> = account.addons(currentSlot)
        .filter { !it.enabled }
        .map { DisabledAddonSummary(it.manifestUrl, listedName(it)) }

    /** What an addon that isn't loaded is called: the name it had, else its address's host. */
    private fun listedName(addon: DeviceAddon): String = addon.name ?: addon.manifestUrl.substringAfter("://").substringBefore('/')

    /** Switches a loaded addon off for this profile: it keeps its place, and isn't asked anything. */
    fun disableAddon(addonId: String) {
        val url = installedUrls[addonId] ?: return
        installed.remove(addonId)
        installedUrls.remove(addonId)
        setAddonEnabled(url, false)
    }

    /** As [disableAddon], for one of [addonHealth]'s, which may not have loaded; the loaded addon's id, if it had. */
    fun disableAddonAt(manifestUrl: String): String? {
        val key = DeviceAccount.addonKey(manifestUrl)
        val loaded = installedUrls.entries.firstOrNull { DeviceAccount.addonKey(it.value) == key }?.key
        if (loaded != null) disableAddon(loaded) else setAddonEnabled(manifestUrl, false)
        return loaded
    }

    /** Switches an addon from [disabledAddons] back on; load the addons again to see it. */
    fun enableAddon(manifestUrl: String) = setAddonEnabled(manifestUrl, true)

    private fun setAddonEnabled(url: String, enabled: Boolean) {
        val key = DeviceAccount.addonKey(url)
        val current = account.addons(currentSlot)
        if (current.none { DeviceAccount.addonKey(it.manifestUrl) == key && it.enabled != enabled }) return
        // Named as it was while loaded, when the list has no name for it.
        setAddons(current.map { if (DeviceAccount.addonKey(it.manifestUrl) == key) it.copy(enabled = enabled, name = it.name ?: knownNames[key]) else it })
    }

    // --- Addon health ---

    /** The orders Addon health can take, the first being the default. */
    val addonHealthOrders: List<AddonHealthOrder> = AddonHealthSort.entries.map { AddonHealthOrder(it.name, it.label) }

    /** The names addons gave when they loaded, by [DeviceAccount.addonKey]: what their health is kept under. */
    private val knownNames = AddonNames(files)

    /** Whether any request is on record, for an addon since removed or another profile's too: there is something to clear. */
    val hasAddonHealth: Boolean get() = !addonHealthLog.isEmpty

    /** How many of its last requests an addon's health covers. */
    val addonHealthWindow: Int get() = AddonHealth.WINDOW_SIZE

    /**
     * How each of the profile's addons answered lately, in the order [orderKey] names: those that
     * didn't load and those switched off too, as on the Android TV.
     */
    fun addonHealth(orderKey: String): List<AddonHealthSummary> {
        // Requests are noted under the addon's own name, which it keeps here when it is off or stops loading.
        val rows = account.addons(currentSlot).map { it to (knownNames[DeviceAccount.addonKey(it.manifestUrl)] ?: listedName(it)) }
        // Health is kept by name: when two addons share one, it can't say which failed, so neither is offered to disable.
        val sharedNames = rows.groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys
        val order = AddonHealthSort.entries.firstOrNull { it.name == orderKey } ?: AddonHealthSort.entries.first()
        return sortByHealth(rows, { it.second }, { addonHealthLog.of(it.second) }, order).map { (addon, name) ->
            val health = addonHealthLog.of(name) ?: AddonHealth(name)
            AddonHealthSummary(
                manifestUrl = addon.manifestUrl,
                name = name,
                requests = health.requests,
                medianMs = health.p50LatencyMs ?: -1L,
                failurePercent = (health.failureRate * 100).toInt(),
                lastSuccessAtMs = health.lastSuccessAtMs ?: 0L,
                lastError = health.lastError,
                failuresInARow = health.consecutiveFailures,
                suggestDisabling = health.shouldSuggestDisabling && addon.enabled && name !in sharedNames
            )
        }
    }

    /** Forgets every addon's request history; it starts again from the next request. */
    fun clearAddonHealth() = addonHealthLog.clear()

    // --- Backup (the phone setup page, #1631) ---

    /**
     * Why addons, settings and backups can't be changed from a phone now, or null when they can:
     * the open profile has parental limits, as the Android TV refuses it for a restricted profile.
     */
    fun phoneChangesBlocked(): String? {
        val limits = limits()
        return if (limits.filters || limits.rules != null) BackupMessages.BLOCKED else null
    }

    /** Profiles a backup leaves out unless their PIN is given. */
    fun backupLockedProfiles(): List<BackupLockedProfile> =
        account.profiles.filter { it.hasPin }.map { BackupLockedProfile(it.slot, it.name, it.isPrimary) }

    /**
     * The Android TV's whole-TV backup of this Apple TV's profiles, from the phone's request
     * (`{"addons": true, "pins": {"<slot>": "1234"}}`): each profile's name, avatar, synced
     * settings, watch progress and watched marks, age limit, and its addon links when asked for.
     * A profile with a PIN is in it only once its PIN, or the main profile's, was given; a wrong
     * one fails the whole backup, as on the Android TV.
     */
    fun exportBackup(request: String, completion: (BackupFile?, String?) -> Unit): FetchRequest = run(completion) {
        phoneChangesBlocked()?.let { error(it) }
        val body = try {
            Json.parseToJsonElement(request) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: JsonObject(emptyMap())
        val asked = BackupRequest.of(body)
        val opened = unlockForBackup(asked.pins)
        val profiles = account.profiles
        val included = profiles.filter { !it.hasPin || it.slot in opened }
        val backup = TvBackupFormat.write(
            profiles = included.map { profile ->
                BackupProfile(
                    name = profile.name,
                    isPrimary = profile.isPrimary,
                    avatarColorHex = profile.avatarColorHex,
                    avatarId = profile.avatarId,
                    hadPin = profile.hasPin,
                    usesPrimaryAddons = if (profile.isPrimary) null else profile.usesPrimaryAddons,
                    // Unpaired, the Apple TV uses no synced settings: what's on disk is a website's from before.
                    settings = if (account.isPaired) account.settings(profile.slot).settings["features"] as? JsonObject else null,
                    progress = if (profile.slot == currentSlot) progress else progressStoreFor(profile.slot).load(),
                    addons = account.addons(profile.slot),
                    parental = TvBackupFormat.parental(profile.isKidsProfile, profile.maxRating, profile.allowUnrated)
                )
            },
            includeAddons = asked.includeAddons,
            leftOut = profiles.filter { it !in included }.map { it.name },
            now = now()
        )
        BackupFile(backup.toString(), profiles.filter { it !in included }.map { it.name })
    }

    /** The slots [pins] open: the main profile's PIN opens every one, else each needs its own. */
    private suspend fun unlockForBackup(pins: Map<Int, String>): Set<Int> {
        val locked = account.profiles.filter { it.hasPin }
        if (locked.isEmpty()) return emptySet()
        val main = locked.firstOrNull { it.isPrimary }
        val mainPin = main?.let { pins[it.slot] }
        // Checked once: each check of a wrong PIN counts toward the profile's lockout.
        val mainVerdict = if (main != null && mainPin != null) account.unlock(main.slot, mainPin, trust = false) else null
        if (mainVerdict == UnlockResult.Opened) return locked.mapTo(HashSet()) { it.slot }
        val opened = HashSet<Int>()
        val wrong = ArrayList<String>()
        var lockedOut = false
        for (profile in locked) {
            val pin = pins[profile.slot] ?: continue
            val verdict = if (profile == main) mainVerdict else account.unlock(profile.slot, pin, trust = false)
            when (verdict) {
                UnlockResult.Opened -> opened += profile.slot
                is UnlockResult.LockedOut -> { wrong += profile.name; lockedOut = true }
                else -> wrong += profile.name
            }
        }
        if (wrong.isNotEmpty()) error(BackupMessages.wrongPin(wrong, lockedOut))
        return opened
    }

    /**
     * Restores a backup's text (the Android TV's or an Apple TV's): the main profile into this
     * Apple TV's main profile, each other into the profile of the same name. Signed in, their synced
     * settings take the backup's on the website (unpaired the Apple TV uses none, so they aren't
     * restored and the message says so); their addons take the backup's when it
     * has them, and its watch progress and watched marks are added to what's here
     * ([TvBackupFormat.mergeProgress]). Profiles are the website's, so one this Apple TV doesn't
     * have, or one with a PIN, is left out. Nothing else changes: not names, avatars or PINs.
     */
    fun restoreBackup(text: String, completion: (BackupRestoreSummary?, String?) -> Unit): FetchRequest = run(completion) {
        phoneChangesBlocked()?.let { error(it) }
        val document = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: error(BackupMessages.NOT_A_BACKUP)
        val contents = try {
            TvBackupFormat.read(document)
        } catch (e: IllegalArgumentException) {
            error(e.message ?: BackupMessages.FAILED)
        }
        val restored = ArrayList<String>()
        val skipped = ArrayList<String>()
        val needPin = ArrayList<String>()
        val settingsNotSaved = ArrayList<String>()
        var settingsNeedSignIn = false
        val used = HashSet<Int>()
        var changedOpen = false
        for (backedUp in contents.profiles) {
            val name = backedUp.name.ifBlank { if (backedUp.isPrimary) "Main profile" else "A profile" }
            val target = TvBackupFormat.matchProfile(backedUp, account.profiles.filter { it.slot !in used })
            if (target == null || target.hasPin) {
                skipped += name
                target?.let { used += it.slot }
                continue
            }
            used += target.slot
            when (restoreInto(target, backedUp)) {
                SettingsRestore.NotSaved -> settingsNotSaved += name
                SettingsRestore.NeedsSignIn -> settingsNeedSignIn = true
                SettingsRestore.Saved, SettingsRestore.None -> Unit
            }
            restored += name
            if (backedUp.hadPin) needPin += name
            if (target.slot == currentSlot || account.addonsSlot(currentSlot) == target.slot) changedOpen = true
        }
        BackupRestoreSummary(
            ok = restored.isNotEmpty(),
            message = BackupMessages.restored(restored, skipped, needPin, contents.unreadable, settingsNotSaved, settingsNeedSignIn),
            restored = restored,
            skipped = skipped,
            changedOpenProfile = changedOpen
        )
    }

    private enum class SettingsRestore { None, Saved, NotSaved, NeedsSignIn }

    /**
     * Restores [backedUp] into [profile]'s slot: progress and addons here first, then settings on
     * the website, so no write here waits on the website (the slot can't change hands meanwhile).
     */
    private suspend fun restoreInto(profile: DeviceProfile, backedUp: BackupProfile): SettingsRestore {
        val slot = profile.slot
        if (slot == currentSlot) {
            update(TvBackupFormat.mergeProgress(progress, backedUp.progress))
        } else {
            val store = progressStoreFor(slot)
            store.save(TvBackupFormat.mergeProgress(store.load(), backedUp.progress))
        }
        // A profile on the main profile's addons has none of its own to restore.
        val addons = backedUp.addons
        if (addons != null && account.addonsSlot(slot) == slot) {
            if (slot == currentSlot) setAddons(addons) else account.setAddons(slot, addons)
        }
        val features = backedUp.settings?.takeIf { it.isNotEmpty() } ?: return SettingsRestore.None
        if (!account.isPaired) return SettingsRestore.NeedsSignIn
        // A failure there leaves the rest restored, and the message says so.
        val saved = try {
            account.editSettings(slot) { TvBackupFormat.withFeatures(it, features) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        return if (saved) SettingsRestore.Saved else SettingsRestore.NotSaved
    }

    // --- Media servers ---

    /** The open profile's Jellyfin, Emby and Plex servers, in the order they were added. */
    fun mediaServers(): List<MediaServerSummary> = servers.accounts(currentSlot).map { it.toSummary() }

    /**
     * Signs the open profile in to a Jellyfin or Emby server ([kind] "jellyfin" or "emby") at
     * [address] ("http://192.168.1.20:8096"); signing in to one already listed replaces it.
     */
    fun signInToMediaServer(
        kind: String,
        address: String,
        user: String,
        password: String,
        completion: (MediaServerSummary?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val serverKind = ServerKind.entries.firstOrNull { it.name.equals(kind, ignoreCase = true) && it != ServerKind.PLEX }
            ?: error("Pick Jellyfin or Emby")
        servers.signIn(currentSlot, serverKind, address, user, password).toSummary()
    }

    /**
     * Connects the open profile to Plex: [onCode] gets the code to enter at plex.tv/link, then
     * [completion] every server the account can reach, once it was entered. Cancel to stop waiting.
     */
    fun linkPlex(onCode: (PlexCode) -> Unit, completion: (List<MediaServerSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        servers.linkPlex(currentSlot) { link ->
            onCode(PlexCode(link.code, link.url, ((link.expiresAtEpochMs - now()) / 1000).coerceAtLeast(0).toInt()))
        }.map { it.toSummary() }
    }

    /**
     * Forgets server [id] for the open profile, then ends its session on the server. Null when
     * done; otherwise why it couldn't be forgotten (the Keychain refused), and it stays.
     */
    fun removeMediaServer(id: String): String? = saving {
        val gone = servers.remove(currentSlot, id) ?: return@saving
        scope.launch { quietly { servers.client(gone.kind).signOut(gone) } }
    }

    /** Turns server [id] on or off without forgetting it. Null when done, else why not. */
    fun setMediaServerEnabled(id: String, on: Boolean): String? = saving {
        servers.update(currentSlot, id) { it.copy(enabled = on) }
    }

    /** Picks or unpicks [libraryId] of server [id] for sources and Home. Null when done, else why not. */
    fun setMediaServerLibrary(id: String, libraryId: String, on: Boolean): String? = saving {
        servers.update(currentSlot, id) { account ->
            account.copy(libraries = account.libraries.map { if (it.id == libraryId) it.copy(selected = on) else it })
        }
    }

    /** Runs a change to the saved servers; its failure as a message, as an exception would end the app in Swift. */
    private inline fun saving(change: () -> Unit): String? = try {
        change()
        null
    } catch (e: Exception) {
        e.message ?: "Couldn't save the change"
    }

    /** Reads server [id]'s libraries again (one added since), keeping which were picked. */
    fun refreshMediaServerLibraries(id: String, completion: (MediaServerSummary?, String?) -> Unit): FetchRequest = run(completion) {
        (servers.refreshLibraries(currentSlot, id) ?: error("That server is no longer signed in")).toSummary()
    }

    /**
     * "Recently added" for each picked library of the open profile's servers, for Home. A server
     * that fails or is slow is left out, as a catalog is.
     */
    fun mediaServerRows(completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val limits = limits()
        val filterRows = savedFilterRows(slot).filter { it.source is FilterRowSource.ServerLibrary }
        coroutineScope {
            val extras = filterRows.map { row -> async { filterRowRow(slot, row)?.let { row.source to it } } }
            val latest = servers.enabled(slot).flatMap { account ->
                account.libraries.filter { it.selected }.map { lib ->
                    async {
                        val items = try {
                            withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.latest(slot, account.id, lib.id) }.orEmpty()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }.let { parental.filter(it, limits) { item -> item.toRef() } }
                        if (items.isEmpty()) null
                        else CatalogRow(
                            CatalogSummary(SERVER_CATALOG, lib.type, "${account.id}|${lib.id}", lib.name),
                            "Recently added in ${lib.name} · ${account.name}",
                            items.map { it.toSummary() }
                        )
                    }
                }
            }.awaitAll().filterNotNull()
            FilterRows.placed(latest, extras.awaitAll().filterNotNull(), ::sourceOfRow)
        }
    }

    /**
     * The Servers page, as the Android TV's: a shelf for each picked library of the open
     * profile's enabled servers, in their order, each its library's first page (newest first, as
     * its View all) or what went wrong and what the shelf offers ([ServerShelfActions]). Empty
     * when no library is picked.
     */
    fun mediaServerShelves(completion: (List<ServerShelfSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val limits = limits()
        coroutineScope {
            servers.enabled(slot).flatMap { account ->
                account.libraries.filter { it.selected }.map { lib ->
                    async {
                        val key = "${account.id}|${lib.id}"
                        val catalog = CatalogSummary(SERVER_CATALOG, lib.type, key, lib.name)
                        fun shelf(items: List<MetaSummary>, hasMore: Boolean, failure: String?) =
                            ServerShelfSummary(key, "${account.name} · ${lib.name}", catalog, account.id, items, hasMore, failure)
                        try {
                            val page = withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.browse(slot, account.id, lib.id, 0, SERVER_PAGE) ?: throw ServerException(ServerFailure.NOT_FOUND) }
                                ?: return@async shelf(emptyList(), false, serverShelfAction(ServerFailure.UNREACHABLE))
                            val items = shownTitles(parental.filter(page, limits) { it.toRef() }, CustomPosterScreens.HOME)
                            shelf(items, page.size >= SERVER_PAGE, null)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            shelf(emptyList(), false, serverShelfAction(serverShelfFailure(e)))
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * Merges what the open profile was watching on its media servers into Continue Watching, as
     * the desktop does (`WatchHistory.mergeRemote`: a server's resume point wins when it is newer
     * than this Apple TV's, and never brings back something finished here). Titles listed by
     * IMDb id only, as addons find them. A server that fails adds nothing. Completes with whether
     * Continue Watching changed.
     */
    fun refreshServerResume(completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val generation = profileGeneration
        val resume = coroutineScope {
            servers.enabled(slot).map { account ->
                async {
                    orNone { withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.client(account.kind).resume(account, SERVER_RESUME_LIMIT) }.orEmpty() }
                        .map { it.toProgressEntry(account.kind.name.lowercase()) }
                }
            }.awaitAll().flatten()
        }
        if (resume.isEmpty() || generation != profileGeneration || slot != currentSlot) return@run false
        val before = progress
        update(WatchHistory.mergeRemote(progress, resume, emptySet()))
        progress != before
    }

    /**
     * Lets go of the media servers' live channel streams handed out with a channel's sources but
     * not playing: all but [playingUrl] (null for none). Sources opened for a channel take a tuner
     * on the server, so leaving them without playing gives it back.
     */
    fun releaseLiveSources(playingUrl: String?) {
        val slot = currentSlot
        scope.launch { quietly { servers.releaseLive(slot, playingUrl) } }
    }

    /**
     * Tells the media server that [streamUrl] (a source from one) stopped playing at [positionMs]
     * of [durationMs], and marks it played there when it finished. Does nothing for any other source.
     */
    fun reportToMediaServer(streamUrl: String, positionMs: Long, durationMs: Long) {
        val slot = currentSlot
        scope.launch { quietly { servers.reportStopped(slot, streamUrl, positionMs, durationMs) } }
    }

    /**
     * Tells the media server that [streamUrl] (a source from one) is playing at [positionMs], as
     * the Android TV does, so the server shows this Apple TV as playing it: the player calls it as
     * playback starts ([paused] false), pauses ([paused] true) and goes on ([paused] false). Does
     * nothing for any other source, or a Live TV channel (only its stop is reported, to close it).
     */
    fun reportMediaServerPlaying(streamUrl: String, positionMs: Long, paused: Boolean) {
        val slot = currentSlot
        scope.launch { quietly { servers.reportPlaying(slot, streamUrl, positionMs, paused) } }
    }

    /** With each progress save while [streamUrl] plays: the server hears where it got to, at most every ten seconds. */
    fun reportMediaServerProgress(streamUrl: String, positionMs: Long) {
        val slot = currentSlot
        scope.launch { quietly { servers.reportPlaying(slot, streamUrl, positionMs, paused = null) } }
    }

    // --- Live TV ---

    private fun liveTvPath(slot: Int) = DeviceProfile.folderOf(slot) + LIVE_TV_FILE

    private fun liveTvPrefs(slot: Int = currentSlot): LiveTvPrefs = LiveTvPrefs.decode(files.read(liveTvPath(slot)))

    /** The open profile's synced Live TV choices, with those made here that its website doesn't have yet. */
    private fun liveTv(): SyncedLiveTv = SyncedLiveTv.from(liveTvPrefs().changes.applyTo(syncedJson() ?: JsonObject(emptyMap())))

    /**
     * Changes the open profile's synced Live TV choices: here at once, and on its website, tried
     * again with each account sync until the website has them. False when they couldn't be kept.
     */
    private fun editLiveTv(prefs: (LiveTvPrefs) -> LiveTvPrefs = { it }, change: (LiveTvChanges) -> LiveTvChanges): Boolean {
        val slot = currentSlot
        if (!editLiveTvPrefs { kept -> prefs(kept).let { it.copy(changes = change(it.changes)) } }) return false
        scope.launch { sendLiveTvChanges(slot) }
        return true
    }

    private val liveTvLock = Mutex()

    /** Sends [slot]'s Live TV choices its website doesn't have yet; without a website they stay on this Apple TV. */
    private suspend fun sendLiveTvChanges(slot: Int) = quietly {
        liveTvLock.withLock {
            val profileId = account.knownProfileId(slot)
            val sent = liveTvPrefs(slot).changes
            if (sent.isEmpty || !account.isPaired) return@withLock
            if (!account.editSettings(slot) { sent.applyTo(it) } || account.knownProfileId(slot) != profileId) return@withLock
            val now = liveTvPrefs(slot)
            files.write(liveTvPath(slot), now.copy(changes = now.changes.after(sent)).encode())
        }
    }

    /** Changes the open profile's Live TV choices; false when they couldn't be written. */
    private fun editLiveTvPrefs(edit: (LiveTvPrefs) -> LiveTvPrefs): Boolean {
        val path = liveTvPath(currentSlot)
        val text = edit(liveTvPrefs()).encode()
        return try {
            files.write(path, text)
            files.read(path) == text
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Whether the open profile shows the Live TV tab, as the Android TV's Live TV setting: off
     * until turned on, and the tab also needs a live source ([liveTvSources]).
     */
    fun liveTvEnabled(): Boolean = liveTv().enabled

    /**
     * Whether the open profile may have Live TV: not a kids profile or one with an age limit, as
     * the Android TV hides its Live TV from a restricted profile. Channels carry no ratings to
     * check, so none is offered there.
     */
    fun liveTvAllowed(): Boolean = limits().allowsLiveTv

    fun setLiveTvEnabled(on: Boolean): Boolean = editLiveTv { it.copy(enabled = on) }

    /** "Start on the last channel": Live TV opens playing [liveChannelToStartOn] rather than on the guide. */
    fun liveTvStartsOnLastChannel(): Boolean = liveTv().startOnLastChannel

    fun setLiveTvStartsOnLastChannel(on: Boolean): Boolean = editLiveTv { it.copy(startOnLastChannel = on) }

    /** The profile's favourite teams, whose games come first in Home's Live now, separated by commas. */
    fun liveTvTeams(): String = liveTv().teams.joinToString(", ")

    fun setLiveTvTeams(text: String): Boolean = editLiveTv { it.copy(teams = text) }

    /** Narrows Home's Live now to [league] (its short name); null for all. */
    fun setLiveTvLeague(league: String?): Boolean =
        editLiveTv { it.copy(league = SportsLeague.entries.firstOrNull { entry -> entry.shortName == league }?.name.orEmpty()) }

    /**
     * The live-TV addon to offer turning Live TV on for, once per profile on this Apple TV, as on
     * the Android TV: nobody turned it on or off, and the profile may have it. Null when there is
     * nothing to offer, or while the website's settings haven't been read.
     */
    fun liveTvOffer(): String? {
        if (!liveTvAllowed() || liveTvPrefs().offered || liveTv().enabledChosen) return null
        if (account.isPaired && files.read(DeviceProfile.folderOf(currentSlot) + DeviceAccount.SETTINGS) == null) return null
        return liveCatalogs().firstOrNull()?.first?.displayName
    }

    /** The offer was answered, whatever the answer: it isn't made again. */
    fun answerLiveTvOffer(turnOn: Boolean): Boolean =
        editLiveTv({ it.copy(offered = true) }) { if (turnOn) it.copy(enabled = true) else it }

    // --- Programme reminders, on this Apple TV only ---

    private fun reminders(): List<LiveTvReminder> = LiveTvReminder.decode(liveTvPrefs().reminders)

    private fun editReminders(edit: (List<LiveTvReminder>) -> List<LiveTvReminder>): Boolean = editLiveTvPrefs { prefs ->
        prefs.copy(reminders = edit(LiveTvReminder.decode(prefs.reminders)).takeIf { it.isNotEmpty() }?.let(LiveTvReminder::encode))
    }

    /** Whether the programme starting at [startMs] on [channelKey] has a reminder. */
    fun hasLiveTvReminder(channelKey: String, startMs: Long): Boolean = LiveTvReminder.keyOf(channelKey, startMs).let { key -> reminders().any { it.key == key } }

    /** Sets a reminder for [programme] on [channelKey], or takes it out. False when it couldn't be saved. */
    fun toggleLiveTvReminder(channelKey: String, programme: LiveProgrammeSummary): Boolean {
        val channel = liveChannels[channelKey] ?: return false
        val reminder = LiveTvReminder.of(channel, LiveProgramme(channelKey, programme.title, programme.startMs, programme.endMs))
        return editReminders { LiveTvReminder.toggled(it, reminder, now()) }
    }

    /** The reminder whose programme is on now; none while the profile has no Live TV, so it is no way in. */
    fun dueLiveTvReminder(): LiveReminderSummary? {
        if (!liveTvAllowed() || !liveTvEnabled()) return null
        return LiveTvReminder.due(reminders(), now())?.let { LiveReminderSummary(it.key, it.title, it.channelName, it.startMs, it.endMs) }
    }

    /** Reminder [key] was answered: it doesn't show again. Its channel, ready to play, to [watch] it. */
    fun answerLiveTvReminder(key: String, watch: Boolean): LiveChannelSummary? {
        val reminder = reminders().firstOrNull { it.key == key }
        editReminders { list -> LiveTvReminder.upcoming(list, now()).filterNot { it.key == key } }
        if (!watch || reminder == null || !liveTvAllowed()) return null
        return known(reminder.channel)
    }

    /** [channel], playable before its source is listed: as listed since, else as it was kept. */
    private fun known(channel: LiveChannel): LiveChannelSummary =
        (liveChannels[channel.key] ?: listed(profileGeneration, listOf(channel)).single()).toSummary()

    // --- What this Apple TV last played on Live TV ---

    /** Channel [channelKey] started playing: "Start on the last channel" opens it next. */
    fun liveChannelStarted(channelKey: String) {
        val channel = liveChannels[channelKey] ?: return
        editLiveTvPrefs { it.copy(lastChannel = LiveLastChannel.of(channel)) }
    }

    /** The channel Live TV opens playing: the last one, while the profile starts on it and its source is still there. */
    fun liveChannelToStartOn(): LiveChannelSummary? {
        if (!liveTvAllowed() || !liveTvStartsOnLastChannel()) return null
        val last = liveTvPrefs().lastChannel?.channel ?: return null
        if (liveTvSources().none { it.key == last.sourceKey }) return null
        return known(last)
    }

    /** The source last picked in the guide on this Apple TV. */
    fun liveTvLastSource(): String? = liveTvPrefs().lastSource

    fun setLiveTvLastSource(sourceKey: String): Boolean = editLiveTvPrefs { it.copy(lastSource = sourceKey) }

    private val liveStreams = LiveStreamMemory()

    /**
     * The stream that last played on channel [videoId], to try before asking its sources, for
     * [liveStartTimeoutMs] ([LiveStreamMemory]). Null when there is none worth trying, or its
     * addon is gone. A media server opens a stream per viewing, so its channels have none.
     */
    fun rememberedLiveSource(type: String, videoId: String): StreamSummary? {
        if (ServerItemRef.isServerId(videoId)) return null
        val link = linkMemory().validLink(LiveStreamMemory.cacheKey(type, videoId), LIVE_LINK_HOURS, now()) ?: return null
        val addonId = link.addonId?.takeIf(installed::containsKey) ?: return null
        if (!liveStreams.worthTrying(link.url)) return null
        return link.toStream().toSummary(badgeMatcher.filtersFor(badgeSettings().rules), addonId)
    }

    val liveStartTimeoutMs: Long get() = LiveStreamMemory.START_TIMEOUT_MS

    /** [source] plays on channel [videoId]: kept as the one to try first. */
    fun liveSourceStarted(type: String, videoId: String, source: StreamSummary) {
        val stream = source.stream ?: return
        val url = source.url ?: return
        liveStreams.played(url)
        if (ServerItemRef.isServerId(videoId) || !LiveStreamMemory.canRemember(url)) return
        saveLinkMemory(currentSlot) { it.withLink(LiveStreamMemory.cacheKey(type, videoId), stream, now(), null, source.addonId) }
    }

    /** [url], the stream tried first on channel [videoId], didn't play. */
    fun liveSourceFailed(type: String, videoId: String, url: String) {
        liveStreams.failed(url)
        saveLinkMemory(currentSlot) { it.withoutLink(LiveStreamMemory.cacheKey(type, videoId), url) }
    }

    /**
     * How long to wait before opening a dropped channel again, after [tries] tries in a row; -1
     * when they are used up.
     */
    fun liveReconnectDelayMs(tries: Int): Long = LiveStreamMemory.RECONNECT_DELAYS_MS.getOrNull(tries) ?: -1L

    /** Whether a dropped channel's address can be opened again; a media server's stream is asked for anew. */
    fun reopensLiveSource(videoId: String): Boolean = !ServerItemRef.isServerId(videoId)

    /** The open profile's addons with live channels, each with the XMLTV guide set for it. */
    fun liveTvGuideAddons(): List<LiveTvGuideAddonSummary> {
        val urls = liveTv().xmltvUrls
        return liveCatalogs().map { it.first }.distinctBy { it.baseUrl }.map { addon ->
            LiveTvGuideAddonSummary(addon.baseUrl, addon.name, urls[addon.baseUrl])
        }
    }

    /**
     * Sets the XMLTV guide of the addon at [addonBaseUrl] to [url]; blank removes it. False when
     * [url] isn't an http(s) address or the setting couldn't be saved. Its channels' guide is read again.
     */
    fun setLiveTvGuideUrl(addonBaseUrl: String, url: String): Boolean {
        val value = url.trim()
        if (value.isNotEmpty() && !isValidXmltvUrl(value)) return false
        val saved = editLiveTv { it.copy(xmltvUrls = it.xmltvUrls + (addonBaseUrl to value)) }
        if (saved) {
            xmltvGuides.clear()
            liveProgrammes.clear()
        }
        return saved
    }

    /** The installed addons' live catalogs (of the `tv` type), in addon order. */
    private fun liveCatalogs(): List<Pair<Addon, CatalogDescriptor>> = installed.values.flatMap { addon ->
        addon.catalogs.filter(LiveTvAddons::isLiveCatalog).map { addon to it }
    }

    /**
     * Where Live TV's channels come from: each live catalog of the profile's addons, then each of
     * its media servers that had channels when last asked ([probeLiveTvServers]); none when
     * [liveTvAllowed] isn't.
     */
    fun liveTvSources(): List<LiveTvSourceSummary> {
        if (!liveTvAllowed()) return emptyList()
        val addonSources = liveCatalogs().map { (addon, catalog) ->
            LiveTvSourceSummary(
                LiveTvAddons.sourceKey(addon, catalog),
                LiveTvAddons.label(addon, catalog),
                LiveTvAddons.genres(catalog),
                LiveTvAddons.genreRequired(catalog)
            )
        }
        return addonSources + liveServerAccounts().map { LiveTvSourceSummary(serverSourceKey(it.id), servers.label(it), emptyList(), false) }
    }

    /** The open profile's servers with Live TV channels, as [probeLiveTvServers] last found; null until asked. */
    private var liveServers: Set<String>? = null
    private var liveServerAsk = 0

    private fun liveServerAccounts(): List<ServerAccount> {
        val found = liveServers ?: return emptyList()
        return servers.enabled(currentSlot).filter { it.id in found }
    }

    /**
     * Asks each of the open profile's media servers whether it has Live TV channels, as the
     * Android TV does before listing a server in its guide. Quiet on failure: a server that can't
     * be reached just isn't a source. Completes with whether the sources changed.
     */
    fun probeLiveTvServers(completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val generation = profileGeneration
        // Only the latest ask is kept: an older one finishing late can't drop a server a newer one found.
        val ask = ++liveServerAsk
        if (!liveTvAllowed()) return@run false
        val found = coroutineScope {
            servers.enabled(slot).map { account ->
                async {
                    val channels = orNone { withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.client(account.kind).liveChannels(account) }.orEmpty() }
                    account.id.takeIf { channels.isNotEmpty() }
                }
            }.awaitAll().filterNotNull().toSet()
        }
        if (generation != profileGeneration || ask != liveServerAsk) return@run false
        val before = liveServers
        liveServers = found
        (before ?: emptySet()) != found
    }

    private fun serverSourceKey(accountId: String) = "$LIVE_SERVER_PREFIX$accountId"

    /** The server behind Live TV source [sourceKey], while it is one with channels. */
    private fun liveServer(sourceKey: String): ServerAccount? {
        val id = sourceKey.removePrefix(LIVE_SERVER_PREFIX).takeIf { sourceKey.startsWith(LIVE_SERVER_PREFIX) } ?: return null
        if (!liveTvAllowed()) error(LIVE_SOURCE_GONE)
        return liveServerAccounts().firstOrNull { it.id == id } ?: error(LIVE_SOURCE_GONE)
    }

    /** Server [account]'s channels, as Live TV lists them: each plays as the server's own item. */
    private suspend fun serverChannels(account: ServerAccount): List<LiveChannel> {
        val sourceKey = serverSourceKey(account.id)
        return servers.client(account.kind).liveChannels(account).map { channel ->
            LiveChannel(
                sourceKey = sourceKey,
                videoId = ServerItemRef(account.id, channel.itemId).encode(),
                type = LIVE_TYPE,
                name = channel.name,
                number = channel.number,
                logo = channel.logo
            )
        }
    }

    /** Channels listed by [liveTvChannels], by key, for their guide and their page. */
    private val liveChannels = HashMap<String, LiveChannel>()

    /** The genre each channel was last listed under, kept with a favourite made of it. */
    private val liveChannelGenres = HashMap<String, String>()

    /** Channels listed in Live TV, by type and id: playing one isn't watching a title (see [isLiveChannel]). */
    private val liveChannelIds = HashSet<String>()

    /**
     * The channels of source [sourceKey], narrowed to [genre] (null for all, or the first genre
     * where the source needs one). A genre with none lists every channel instead, as on the
     * Android TV. A catalog is paged through up to [LiveTvAddons.MAX_CHANNELS]; a later page
     * that fails keeps what loaded.
     */
    fun liveTvChannels(sourceKey: String, genre: String?, completion: (LiveChannelList?, String?) -> Unit): FetchRequest = run(completion) {
        val generation = profileGeneration
        liveServer(sourceKey)?.let { account ->
            return@run LiveChannelList(listed(generation, serverChannels(account)).map { it.toSummary() }, false)
        }
        val (addon, catalog) = liveSource(sourceKey)
        val required = LiveTvAddons.genreRequired(catalog)
        val picked = genre?.takeIf { it.isNotBlank() } ?: if (required) LiveTvAddons.genres(catalog).firstOrNull() else null
        var channels = pagedChannels(addon, catalog, sourceKey, picked)
        var widened = false
        if (channels.isEmpty() && picked != null && !required) {
            channels = pagedChannels(addon, catalog, sourceKey, null)
            widened = true
        }
        val kept = listed(generation, channels)
        if (picked != null && !widened) kept.forEach { liveChannelGenres[it.key] = picked }
        LiveChannelList(kept.map { it.toSummary() }, widened)
    }

    /** Live catalog [sourceKey], while the profile may have Live TV. */
    private fun liveSource(sourceKey: String): Pair<Addon, CatalogDescriptor> {
        if (!liveTvAllowed()) error(LIVE_SOURCE_GONE)
        return liveCatalogs().firstOrNull { (a, c) -> LiveTvAddons.sourceKey(a, c) == sourceKey } ?: error(LIVE_SOURCE_GONE)
    }

    /**
     * Keeps [channels] for their guide and page, and marks them live; read under profile
     * [generation], so a list that loaded after another profile opened (or Live TV stopped being
     * allowed) is neither kept nor handed back.
     */
    private fun listed(generation: Int, channels: List<LiveChannel>): List<LiveChannel> {
        if (generation != profileGeneration || !liveTvAllowed()) error(LIVE_SOURCE_GONE)
        channels.forEach { liveChannels[it.key] = it }
        liveChannelIds += channels.map { liveId(it.type, it.videoId) }
        return channels
    }

    /**
     * The favourite channels of source [sourceKey]. A source that needs a genre is read genre by
     * genre until every favourite is found, so one outside the first genre still shows: first the
     * genres the favourites were made in (each one, however many genres the source has), then, for
     * a favourite saved without one, the others up to [LiveTvAddons.MAX_FAVOURITE_GENRES].
     */
    fun liveTvFavouriteChannels(sourceKey: String, completion: (LiveChannelList?, String?) -> Unit): FetchRequest = run(completion) {
        val generation = profileGeneration
        val server = liveServer(sourceKey)
        val wanted = liveTv().favourites.filter { it.startsWith("$sourceKey|") }.toSet()
        if (wanted.isEmpty()) return@run LiveChannelList(emptyList(), false)
        if (server != null) {
            return@run LiveChannelList(listed(generation, serverChannels(server).filter { it.key in wanted }).map { it.toSummary() }, false)
        }
        val (addon, catalog) = liveSource(sourceKey)
        val found = LinkedHashMap<String, LiveChannel>()
        val genres: List<String?> = if (LiveTvAddons.genreRequired(catalog)) {
            val all = LiveTvAddons.genres(catalog)
            val saved = liveTvPrefs().favouriteGenres
            val known = wanted.mapNotNull { saved[it] }.filter { it in all }.distinct()
            val unknown = wanted.any { saved[it] !in all }
            known + if (unknown) (all - known.toSet()).take(LiveTvAddons.MAX_FAVOURITE_GENRES) else emptyList()
        } else {
            listOf(null)
        }
        for (genre in genres) {
            val page = try {
                pagedChannels(addon, catalog, sourceKey, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One genre that fails doesn't hide the favourites found in the others.
                if (genres.size == 1) throw e else continue
            }
            page.filter { it.key in wanted && it.key !in found }.forEach { found[it.key] = it }
            if (found.size == wanted.size) break
        }
        LiveChannelList(listed(generation, found.values.toList()).map { it.toSummary() }, false)
    }

    private suspend fun pagedChannels(addon: Addon, catalog: CatalogDescriptor, sourceKey: String, genre: String?): List<LiveChannel> {
        val supportsSkip = catalog.supportsExtra("skip")
        val extra = if (genre != null) mapOf(LiveTvAddons.GENRE_EXTRA to genre) else emptyMap()
        var channels = emptyList<LiveChannel>()
        var skip = 0
        while (true) {
            val page = try {
                addons.catalog(addon, catalog, skip = skip, extra = extra)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (skip == 0) throw e else break
            }
            val before = channels.size
            channels = LiveTvAddons.added(channels, page.map { LiveTvAddons.channelOf(sourceKey, catalog.apiType, it) })
            if (!supportsSkip || page.isEmpty() || channels.size == before || channels.size >= LiveTvAddons.MAX_CHANNELS) break
            skip += page.size
        }
        return channels
    }

    /** XMLTV guides by address, with when they were read and the time they cover; a null guide is a failed read. */
    private val xmltvGuides = HashMap<String, Triple<XmltvGuide?, Long, Long>>()
    private val xmltvLock = Mutex()
    private val guideHttp: HttpTransport = http
    /** Where a guide file is parsed, off the main thread; tests set their own. */
    internal var guideDispatcher: CoroutineDispatcher = Dispatchers.Default

    /**
     * The XMLTV guide at [url], read once for a day of programmes and kept for [XMLTV_TTL_MS]; a
     * failed read is retried after [XMLTV_RETRY_MS], not on every row. Gzipped files are unpacked.
     */
    private suspend fun xmltvGuide(url: String, at: Long): XmltvGuide? = xmltvLock.withLock {
        xmltvGuides[url]?.takeIf { (guide, readAt, until) ->
            if (guide == null) at - readAt < XMLTV_RETRY_MS else at - readAt < XMLTV_TTL_MS && until >= at + LIVE_SERVER_GUIDE_MS
        }?.let { return@withLock it.first }
        val until = at + XMLTV_KEEP_AHEAD_MS
        val guide = try {
            withTimeoutOrNull(XMLTV_TIMEOUT_MS) {
                readXmltv(url, XmltvReader(at - XMLTV_KEEP_BEHIND_MS, until))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        xmltvGuides[url] = Triple(guide, at, until)
        guide
    }

    /**
     * The guide file at [url], read by [reader] as it downloads: a day of a big provider's guide
     * is hundreds of megabytes unpacked, more than an Apple TV gives an app. A transport that has
     * no bytes to give (a test's) hands over its text.
     */
    private suspend fun readXmltv(url: String, reader: XmltvReader): XmltvGuide {
        val transport = guideHttp
        if (transport !is ByteTransport) {
            val response = transport.execute(HttpRequest.get(url))
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return withContext(guideDispatcher) {
                reader.feed(response.body)
                reader.finish()
            }
        }
        val unpacker = GuideUnpacker(XMLTV_MAX_TEXT)
        try {
            transport.stream(url, XMLTV_MAX_DOWNLOAD) { bytes, length ->
                withContext(guideDispatcher) { unpacker.feed(bytes, length, reader::feed) }
            }
            return withContext(guideDispatcher) {
                unpacker.finish(reader::feed)
                reader.finish()
            }
        } finally {
            unpacker.close()
        }
    }

    /** Programmes read from channels' meta, by channel key, with when they were read. */
    private val liveProgrammes = HashMap<String, Pair<List<LiveProgramme>, Long>>()

    /**
     * What is on channel [channelKey] from now on, when its addon lists programmes in the
     * channel's meta, as some IPTV addons do (the Android TV's guide without an XMLTV file).
     * Read again after half an hour; a read that fails keeps the guide read before. Empty when there is no guide.
     */
    fun liveTvProgrammes(channelKey: String, completion: (List<LiveProgrammeSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val channel = liveChannels[channelKey] ?: return@run emptyList()
        val at = now()
        programmesOf(channel, at).filter { it.endMs > at }.map { it.toSummary() }
    }

    /**
     * The [channels] (one source's) that [query] finds by name, number or a programme still to
     * end, as the Android TV's guide search. A guide that comes whole (a server's, or the addon's
     * XMLTV file) is read first; one asked for per channel is searched as far as it has loaded.
     * [windowStart] and [widthMs] are the time shown.
     */
    fun searchLiveGuide(
        channels: List<LiveChannelSummary>,
        query: String,
        windowStart: Long,
        widthMs: Long,
        completion: (LiveGuideFound?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val at = now()
        val listed = channels.map { liveChannels[it.key] ?: it.toChannel() }
        quietly { readWholeGuide(listed, at) }
        val programmes = listed.associate { it.key to liveProgrammes[it.key]?.first.orEmpty() }
        withContext(guideDispatcher) {
            val found = LiveTvGuideSearch.channels(listed, programmes, query, LiveGuideWindow.startFor(at))
            val window = LiveTvGuideSearch.windowFor(found, programmes, query, windowStart, at, widthMs)
            LiveGuideFound(found.map { it.toSummary() }, window?.let(::LiveGuideTime))
        }
    }

    /** Reads the guide of [channels] when their source gives it whole; nothing for one asked for per channel. */
    private suspend fun readWholeGuide(channels: List<LiveChannel>, at: Long) {
        val source = channels.firstOrNull()?.sourceKey ?: return
        if (source.startsWith(LIVE_SERVER_PREFIX)) {
            for (read in 0 until LIVE_NOW_SERVER_READS) {
                val missing = channels.firstOrNull { fresh(it.key, at) == null } ?: break
                serverProgrammes(missing, at)
                if (fresh(missing.key, at) == null) break
            }
            return
        }
        val owner = liveCatalogs().firstOrNull { (a, c) -> LiveTvAddons.sourceKey(a, c) == source }?.first ?: return
        val guide = liveTv().xmltvUrls[owner.baseUrl]?.let { xmltvGuide(it, at) } ?: return
        val missing = channels.filter { fresh(it.key, at) == null }
        val read = withContext(guideDispatcher) {
            missing.mapNotNull { channel ->
                guide.match(channel.tvgId, channel.videoId, channel.name)?.let { id -> channel.key to guide.programmesFor(id).map { it.toProgramme(channel.key) } }
            }
        }
        read.forEach { (key, programmes) -> liveProgrammes[key] = programmes to at }
    }

    /** [channel]'s guide, from what was read in the last half hour or its source: a server, an XMLTV file, or its meta. */
    private suspend fun programmesOf(channel: LiveChannel, at: Long): List<LiveProgramme> {
        val channelKey = channel.key
        fresh(channelKey, at)?.let { return it }
        serverProgrammes(channel, at)?.let { return it }
        val owner = liveCatalogs().firstOrNull { (a, c) -> LiveTvAddons.sourceKey(a, c) == channel.sourceKey }?.first
            ?: return emptyList()
        // The addon's XMLTV guide first, as on the Android TV; a channel it doesn't name falls back to the meta.
        liveTv().xmltvUrls[owner.baseUrl]?.let { url -> xmltvGuide(url, at) }?.let { guide ->
            guide.match(channel.tvgId, channel.videoId, channel.name)?.let { id ->
                return guide.programmesFor(id).map { it.toProgramme(channelKey) }.also { liveProgrammes[channelKey] = it to at }
            }
        }
        if (!LiveTvAddons.servesMeta(owner, channel.type)) return emptyList()
        val meta = try {
            withTimeoutOrNull(LIVE_META_TIMEOUT_MS) { addons.meta(listOf(owner), channel.type, channel.videoId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
            // A read that fails or is slow keeps the guide read last time, so now and next stay.
        } ?: return liveProgrammes[channelKey]?.first.orEmpty()
        return LiveTvAddons.programmesFromVideos(channelKey, meta.videos).also { liveProgrammes[channelKey] = it to at }
    }

    /**
     * A server channel's guide for the next [LIVE_SERVER_GUIDE_MS], kept like an addon's; null
     * for an addon channel. A server that fails or is slow gives no guide this time.
     */
    private suspend fun serverProgrammes(channel: LiveChannel, at: Long): List<LiveProgramme>? {
        if (!channel.sourceKey.startsWith(LIVE_SERVER_PREFIX)) return null
        val ref = ServerItemRef.parse(channel.videoId) ?: return emptyList()
        val account = servers.enabled(currentSlot).firstOrNull { it.id == ref.connectionId } ?: return emptyList()
        // A read already on its way for this server may bring this channel's guide: wait for it first.
        serverGuideReads[account.id]?.takeIf { it.isActive }?.let { pending ->
            awaitGuideRead(pending)
            fresh(channel.key, at)?.let { return it }
        }
        val read = scope.async { readServerGuide(account, channel, at) }
        serverGuideReads[account.id] = read
        awaitGuideRead(read)
        if (serverGuideReads[account.id] === read) serverGuideReads.remove(account.id)
        return liveProgrammes[channel.key]?.first.orEmpty()
    }

    /** Waits for [read]; one stopped because another profile opened just ends, as a failed read does. */
    private suspend fun awaitGuideRead(read: Deferred<Unit>) {
        try {
            read.await()
        } catch (e: CancellationException) {
            if (!read.isCancelled) throw e
        }
    }

    /** The guide kept for [channelKey] while it is under half an hour old; null otherwise. */
    private fun fresh(channelKey: String, at: Long): List<LiveProgramme>? =
        liveProgrammes[channelKey]?.takeIf { at - it.second < LIVE_META_TTL_MS }?.first

    /** Server guide reads on their way, by server: rows asking at once share one. */
    private val serverGuideReads = HashMap<String, Deferred<Unit>>()

    /**
     * Reads the guide of [channel] and of the other channels listed from its server whose guide is
     * missing or old, at most [LIVE_SERVER_GUIDE_BATCH], in one request: a Plex guide is the whole
     * lineup's grid whatever is asked, and a guide row asks for its channel each, so one request
     * a row would read it again for every row (as the Android TV reads its guide once for all).
     */
    private suspend fun readServerGuide(account: ServerAccount, channel: LiveChannel, at: Long) {
        val wanted = (listOf(channel) + liveChannels.values.filter { other ->
            other.key != channel.key && other.sourceKey == channel.sourceKey && fresh(other.key, at) == null
        }).mapNotNull { c ->
            ServerItemRef.parse(c.videoId)?.takeIf { it.connectionId == account.id }?.let { c to it.itemId }
        }.take(LIVE_SERVER_GUIDE_BATCH)
        val read = try {
            withTimeoutOrNull(LIVE_META_TIMEOUT_MS) {
                servers.client(account.kind).livePrograms(account, wanted.map { it.second }, at, at + LIVE_SERVER_GUIDE_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return // A read that fails or is slow keeps the guides read before, and is tried again.
        val byChannel = read.groupBy { it.channelItemId }
        wanted.forEach { (c, itemId) ->
            val before = liveProgrammes[c.key]?.first.orEmpty()
            val programmes = byChannel[itemId].orEmpty()
                .map { program ->
                    LiveProgramme(
                        channelKey = c.key,
                        // The programme, then its episode, as the Android TV's guide has them.
                        title = program.episodeTitle?.takeIf { it.isNotBlank() }?.let { "${program.title}: $it" } ?: program.title,
                        startMs = program.startMs,
                        endMs = program.endMs,
                        description = program.overview,
                        categories = program.genres,
                        previouslyShown = program.isRepeat,
                        image = program.image
                    )
                }
                // An empty answer is kept for the half hour too, so a channel without a guide isn't asked each minute.
                .ifEmpty { before }
            liveProgrammes[c.key] = programmes to at
        }
    }

    // --- Channel numbers and Home's Live now row ---

    /**
     * The number shown for each of [channels], by key: its own, or its place in the list when none
     * of them has one ([LiveTvLineup.numberOf]). A channel without one can't be typed.
     */
    fun liveChannelNumbers(channels: List<LiveChannelSummary>): Map<String, String> {
        val byPlace = channels.none { !it.number.isNullOrBlank() }
        return channels.withIndex().mapNotNull { (index, channel) ->
            val number = if (byPlace) (index + 1).toString() else channel.number?.takeIf { it.isNotBlank() }
            number?.let { channel.key to it }
        }.toMap()
    }

    /** The channel of [channels] a typed [entry] means, as on the Android TV; null when there is none. */
    fun liveChannelByNumber(channels: List<LiveChannelSummary>, entry: String): LiveChannelSummary? {
        val found = LiveTvLineup(channels.map { it.toChannel() }, currentKey = "").byNumber(entry) ?: return null
        return channels.firstOrNull { it.key == found.key }
    }

    /** What one look at the guides found for Live now; [owner] is what it was looked up with. */
    private class LiveNowLook(val owner: String, val at: Long, val candidates: List<LiveSports.Candidate>, val lineups: Map<String, List<LiveChannel>>)

    private var liveNowLook: LiveNowLook? = null
    private val liveNowLock = Mutex()

    /** Whether Home shows Live now: Live TV is on and allowed, on a Home that isn't Simple, and the layout doesn't hide the row. */
    private fun showsLiveNow(): Boolean = liveTvEnabled() && liveTvAllowed() && !isSimpleProfile && !homeRowHidden(DeviceHomeRows.LIVE_NOW)

    private fun homeRowHidden(key: String): Boolean = DeviceHomeRows.isHidden(account.homeLayout(currentSlot), key)

    /** What the look is read with: another profile, source or guide file looks again. */
    private fun liveNowOwner(): String =
        (listOf(profileGeneration.toString()) + liveTvSources().map { it.key } + liveTv().xmltvUrls.map { "${it.key}=${it.value}" }).joinToString("\n")

    /**
     * Home's Live now row (the Android TV's `builtin_live_now`): the games being played now on
     * the profile's channels, found from their guides ([LiveSports]): those of its favourite teams
     * first, then favourite channels; narrowed to the league picked while it has a game on.
     * The guides are looked at again after [LIVE_NOW_TTL_MS]; between looks a game that ended
     * leaves. Quiet: a source that fails or is slow is left out.
     */
    fun liveNow(completion: (LiveNowSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val none = LiveNowSummary(emptyList(), emptyList(), null)
        if (!showsLiveNow()) return@run none
        val generation = profileGeneration
        val at = now()
        val candidates = liveNowLock.withLock {
            val owner = liveNowOwner()
            val kept = liveNowLook?.takeIf { it.owner == owner && at - it.at in 0 until LIVE_NOW_TTL_MS }
            (kept ?: lookForLiveNow(owner, at).also { if (generation == profileGeneration) liveNowLook = it }).candidates
        }
        if (generation != profileGeneration || !showsLiveNow()) return@run none
        val chosen = liveTv()
        val games = withContext(guideDispatcher) {
            LiveSports.onNow(candidates, at, chosen.favourites, max = Int.MAX_VALUE, teams = chosen.teams)
        }
        val leagues = LiveSports.leaguesIn(games).takeIf { it.size > 1 }.orEmpty()
        val league = chosen.league?.takeIf { it in leagues }
        LiveNowSummary(
            games.filter { league == null || it.league == league }.take(LiveSports.MAX_ITEMS).map { it.toSummary() },
            leagues.map { it.shortName },
            league?.shortName
        )
    }

    /**
     * The channels the player steps through for channel [channelKey] opened from Live now: its
     * source's, as the look at its guide listed them.
     */
    fun liveNowLineup(channelKey: String): List<LiveChannelSummary> {
        if (!liveTvAllowed()) return emptyList()
        val channel = liveChannels[channelKey] ?: return emptyList()
        val lineup = liveNowLook?.lineups?.get(channel.sourceKey).orEmpty()
        return (if (lineup.any { it.key == channelKey }) lineup else listOf(channel)).map { it.toSummary() }
    }

    private suspend fun lookForLiveNow(owner: String, at: Long): LiveNowLook = coroutineScope {
        val generation = profileGeneration
        val servers = liveServerAccounts().map { account -> serverSourceKey(account.id) to suspend { serverLiveNow(account, generation, at) } }
        val addons = liveCatalogs().map { (addon, catalog) ->
            LiveTvAddons.sourceKey(addon, catalog) to suspend { addonLiveNow(addon, catalog, generation, at) }
        }
        val looks = (addons + servers).map { (key, look) ->
            async {
                try {
                    withTimeoutOrNull(LIVE_NOW_SOURCE_TIMEOUT_MS) { look() }?.let { key to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
        LiveNowLook(owner, at, looks.flatMap { it.second.second }, looks.associate { (key, look) -> key to look.first })
    }

    /** A server's channels, and what its guide has for them: a server's guide is read for many channels at once. */
    private suspend fun serverLiveNow(account: ServerAccount, generation: Int, at: Long): Pair<List<LiveChannel>, List<LiveSports.Candidate>> {
        val channels = listed(generation, serverChannels(account))
        // Each read brings up to [LIVE_SERVER_GUIDE_BATCH] of the channels still missing a guide.
        for (read in 0 until LIVE_NOW_SERVER_READS) {
            val missing = channels.firstOrNull { fresh(it.key, at) == null } ?: break
            serverProgrammes(missing, at)
            if (fresh(missing.key, at) == null) break
        }
        return channels to channels.flatMap { channel ->
            liveProgrammes[channel.key]?.first.orEmpty().map { LiveSports.Candidate(channel, it) }
        }
    }

    /**
     * An addon catalog's channels and guide: every channel with an XMLTV file; without one, where
     * each channel's guide is a request of its own, only those of its sports genres and those
     * named like sports channels, up to [LIVE_NOW_MAX_LOOKUPS]. Null when nothing says what's on.
     */
    private suspend fun addonLiveNow(
        addon: Addon,
        catalog: CatalogDescriptor,
        generation: Int,
        at: Long
    ): Pair<List<LiveChannel>, List<LiveSports.Candidate>>? {
        val sourceKey = LiveTvAddons.sourceKey(addon, catalog)
        val url = liveTv().xmltvUrls[addon.baseUrl]
        if (url == null && !LiveTvAddons.servesMeta(addon, catalog.apiType)) return null
        val sports = LinkedHashMap<String, LiveChannel>()
        for (genre in LiveTvAddons.genres(catalog).filter(LiveSports::isSportsGenre).take(LIVE_NOW_MAX_SPORTS_GENRES)) {
            val found = try {
                pagedChannels(addon, catalog, sourceKey, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            found.forEach { channel ->
                if (channel.key !in sports) sports[channel.key] = channel
                if (channel.key !in liveChannelGenres && generation == profileGeneration) liveChannelGenres[channel.key] = genre
            }
        }
        // A catalog that can't be listed without a genre has no "every channel".
        val every = if (LiveTvAddons.genreRequired(catalog)) emptyList() else pagedChannels(addon, catalog, sourceKey, null)
        if (url != null) {
            val channels = listed(generation, (sports.values + every).distinctBy { it.key })
            // Read apart from this look: a big file that outlasts it is still there for the next one.
            val guide = scope.async { xmltvGuide(url, at) }.await() ?: return null
            val until = at + LIVE_NOW_TTL_MS
            val candidates = withContext(guideDispatcher) {
                channels.flatMap { channel ->
                    val id = guide.match(channel.tvgId, channel.videoId, channel.name) ?: return@flatMap emptyList()
                    guide.programmesFor(id).filter { it.endMs > at && it.startMs <= until }
                        .map { LiveSports.Candidate(channel, it.toProgramme(channel.key), inSportsGenre = channel.key in sports) }
                }
            }
            return every.ifEmpty { channels } to candidates
        }
        val channels = listed(
            generation,
            (sports.values + every.filter { LiveSports.isSportsChannelName(it.name) }).distinctBy { it.key }.take(LIVE_NOW_MAX_LOOKUPS)
        )
        val candidates = coroutineScope {
            channels.map { channel ->
                async { programmesOf(channel, at).map { LiveSports.Candidate(channel, it, inSportsGenre = channel.key in sports) } }
            }.awaitAll().flatten()
        }
        return channels to candidates
    }

    /** The open profile's favourite channels, by key. */
    fun liveTvFavourites(): List<String> = liveTv().favourites.toList()

    /** Adds [channelKey] to the favourites, or takes it out. False when it couldn't be saved. */
    fun toggleLiveTvFavourite(channelKey: String): Boolean {
        val adding = channelKey !in liveTv().favourites
        val genre = liveChannelGenres[channelKey].takeIf { adding }
        return editLiveTv({ prefs ->
            prefs.copy(favouriteGenres = if (genre == null) prefs.favouriteGenres - channelKey else prefs.favouriteGenres + (channelKey to genre))
        }) { it.copy(favourites = it.favourites + (channelKey to adding)) }
    }

    /** The genre last picked for [sourceKey]; null for All, or none picked yet. */
    fun liveTvGenre(sourceKey: String): String? = liveTv().genres[sourceKey]

    fun setLiveTvGenre(sourceKey: String, genre: String?): Boolean =
        editLiveTv { it.copy(genres = it.genres + (sourceKey to genre.orEmpty())) }

    /**
     * Whether [id] of [type], playing [videoId], is a live channel. Playing one isn't watching a
     * title: no resume point, Continue Watching, scrobble or queue, as the Android TV treats a
     * channel from its guide. A channel Live TV listed is one by its type and id, so a movie an
     * addon happens to list under the same id isn't taken for a channel. So is one opened from
     * anywhere else (Search, Home, after a restart), by the type it plays as, as the Android TV
     * marks one (`LiveTvChannels.markIfLiveChannel`): the `channel` type, or the Stremio `tv` type
     * playing the title itself. Fetch also uses `tv` for shows, but a show plays an episode, whose
     * video id is never the show's.
     */
    fun isLiveChannel(type: String, id: String, videoId: String = id): Boolean =
        liveId(type, id) in liveChannelIds ||
            type.equals("channel", ignoreCase = true) ||
            (type.equals("tv", ignoreCase = true) && videoId == id)

    private fun liveId(type: String, id: String) = type.lowercase() + "\u0000" + id

    /** Channel [channelKey]'s page, from what its catalog said, to ask its sources from; null once unknown. */
    /** Recordings handed out by [liveTvRecordings], by id, for their page. */
    /** The last list [liveTvRecordings] gave, and the profile it was for: only that profile may open them. */
    private var liveRecordings: Map<String, LiveRecordingSummary> = emptyMap()
    private var liveRecordingsGeneration: Int? = null

    /**
     * The finished recordings of the open profile's servers that have Live TV, newest first per
     * server, as the Android TV's guide lists them. A server that fails or is slow is left out.
     */
    fun liveTvRecordings(completion: (List<LiveRecordingSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        if (!liveTvAllowed()) return@run emptyList()
        val generation = profileGeneration
        val found = coroutineScope {
            liveServerAccounts().map { account ->
                async {
                    val recordings = try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.client(account.kind).liveRecordings(account, LIVE_RECORDING_LIMIT) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val label = servers.label(account)
                    recordings.map { LiveRecordingSummary(ServerItemRef(account.id, it.itemId).encode(), it.name, it.image, it.overview, label) }
                }
            }.awaitAll().flatten()
        }
        // A profile switched to meanwhile gets nothing: the list was asked with the other one's servers.
        if (generation != profileGeneration) return@run emptyList()
        // The whole list is replaced, so a recording gone from its server, or a server turned off, goes too.
        liveRecordings = found.associateBy { it.id }
        liveRecordingsGeneration = generation
        found
    }

    /**
     * The recording [id] from the last list, while the profile that listed it is still open, may
     * use Live TV, and still has that recording's server on and known to have Live TV.
     */
    private fun liveRecording(id: String): LiveRecordingSummary? {
        if (!liveTvAllowed() || liveRecordingsGeneration != profileGeneration) return null
        val recording = liveRecordings[id] ?: return null
        val server = ServerItemRef.parse(id)?.connectionId ?: return null
        return recording.takeIf { liveServerAccounts().any { it.id == server } }
    }

    /** The page a recording from [liveTvRecordings] plays from; null for any other id. */
    fun liveRecordingPage(id: String): MetaDetail? {
        val recording = liveRecording(id) ?: return null
        // Kept as a movie, as a title's page keeps one, so playback can save its resume point
        // and Continue Watching can show it (targetFor); a page already opened stays as it is.
        metas.getOrPut(recording.id) {
            Meta(
                id = recording.id,
                type = ContentType.MOVIE,
                name = recording.name,
                poster = recording.image,
                posterShape = PosterShape.POSTER,
                background = recording.image,
                logo = null,
                description = recording.overview,
                releaseInfo = null,
                imdbRating = null,
                genres = emptyList(),
                runtime = null,
                director = emptyList(),
                cast = emptyList(),
                videos = emptyList(),
                country = null,
                awards = null,
                language = null,
                links = emptyList(),
            )
        }
        return MetaDetail(
            id = recording.id,
            type = RECORDING_TYPE,
            name = recording.name,
            poster = recording.image,
            background = recording.image,
            logo = null,
            overview = recording.overview,
            releaseInfo = null,
            runtime = null,
            genres = emptyList(),
            imdbRating = null,
            seasons = emptyList()
        )
    }

    fun liveChannelPage(channelKey: String): MetaDetail? {
        if (!liveTvAllowed()) return null
        val channel = liveChannels[channelKey] ?: return null
        return MetaDetail(
            id = channel.videoId,
            type = channel.type,
            name = channel.name,
            poster = channel.logo,
            background = null,
            logo = channel.logo,
            overview = channel.description,
            releaseInfo = null,
            runtime = null,
            genres = emptyList(),
            imdbRating = null,
            seasons = emptyList()
        )
    }

    // --- Filter rows ---

    private fun filterRowsPath(slot: Int) = DeviceProfile.folderOf(slot) + FILTER_ROWS_FILE

    /** The profile's filter rows, kept on this Apple TV, as the Android TV keeps them on each TV. */
    private fun savedFilterRows(slot: Int = currentSlot): List<FilterRow> = FilterRows.decode(files.read(filterRowsPath(slot)))

    /** What each source offered now is, with what the editor shows of it. */
    private fun filterRowChoices(): List<Pair<FilterRowSource, FilterRowSourceOption>> {
        val libraries = servers.enabled(currentSlot).flatMap { account ->
            account.libraries.filter { it.selected }.map { lib ->
                val source = FilterRowSource.ServerLibrary(account.id, lib.id)
                source to FilterRowSourceOption(FilterRows.sourceKey(source), "${lib.name} · ${account.name}", isServer = true, genres = emptyList(), genreRequired = false)
            }
        }
        val catalogs = installed.values.flatMap { addon ->
            addon.catalogs
                .filter { catalog ->
                    !catalog.isSearchOnlyCatalog() &&
                        catalog.supportsExtra(GENRE_EXTRA) &&
                        catalog.extra.none { it.isRequired && !it.name.equals(GENRE_EXTRA, ignoreCase = true) }
                }
                .map { catalog ->
                    val source = FilterRowSource.AddonCatalog(addon.id, catalog.apiType, catalog.id)
                    val genres = catalog.extra.firstOrNull { it.name.equals(GENRE_EXTRA, ignoreCase = true) }?.options.orEmpty()
                        .filterNot { it.isBlank() || it.trim().equals("none", ignoreCase = true) }
                        .distinctBy { it.trim().lowercase() }
                    source to FilterRowSourceOption(
                        FilterRows.sourceKey(source),
                        "${addon.displayName} · ${catalog.name} (${catalog.apiType})",
                        isServer = false,
                        genres = genres,
                        genreRequired = catalog.requiresExtra(GENRE_EXTRA)
                    )
                }
        }
        return libraries + catalogs
    }

    /**
     * What a filter row can read from, as the Android TV offers it: each picked library of the
     * profile's servers, and each addon catalog that takes a genre and needs nothing else.
     */
    fun filterRowSources(): List<FilterRowSourceOption> = filterRowChoices().map { it.second }

    /** The open profile's filter rows, in the order they were made, for Settings › Filter rows. */
    fun filterRows(): List<FilterRowSummary> {
        val labels = filterRowSources().associate { it.key to it.label }
        return savedFilterRows().map { it.toSummary(labels) }
    }

    /** The genres a row of [sourceKey] can pick: an addon catalog's own, or as its server lists them. */
    fun filterRowGenres(sourceKey: String, completion: (List<String>?, String?) -> Unit): FetchRequest = run(completion) {
        val (source, option) = filterRowChoices().firstOrNull { it.second.key == sourceKey } ?: error(FILTER_ROW_GONE)
        if (source is FilterRowSource.ServerLibrary) servers.genres(currentSlot, source.accountId, source.libraryId) else option.genres
    }

    /**
     * Saves filter row [id] (a new id adds one at the end): [title], or when blank its genre and
     * source; numbers of 0 mean any, as in [FilterRowSummary]. An addon catalog keeps only the
     * genre. False when the source is gone, a genre it needs is missing, or it couldn't be written.
     */
    fun saveFilterRow(
        id: String,
        title: String,
        sourceKey: String,
        genre: String?,
        yearFrom: Int,
        yearTo: Int,
        watched: String,
        minRating: Double,
        sort: String,
        descending: Boolean
    ): Boolean {
        val (source, option) = filterRowChoices().firstOrNull { it.second.key == sourceKey } ?: return false
        val filters = filterRowFilters(genre, yearFrom, yearTo, watched, minRating, sort, descending)
        val row = FilterRows.normalized(FilterRow(id, title, source, filters))
        if (option.genreRequired && row.filters.genre == null) return false
        val named = if (row.title.isNotEmpty()) row else row.copy(title = listOfNotNull(row.filters.genre, option.label).joinToString(" · "))
        return writeFilterRows(FilterRows.saved(savedFilterRows(), named))
    }

    /** Deletes filter row [id]. False when it couldn't be written. */
    fun removeFilterRow(id: String): Boolean = writeFilterRows(savedFilterRows().filterNot { it.id == id })

    /** Writes the open profile's rows, read back to be sure they were kept. */
    private fun writeFilterRows(rows: List<FilterRow>): Boolean {
        val path = filterRowsPath(currentSlot)
        val text = FilterRows.encode(rows)
        return try {
            files.write(path, text)
            files.read(path) == text
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** A page of [row]'s titles from [skip]: the server narrows a library; an addon gets the genre. */
    private suspend fun filterRowPage(slot: Int, row: FilterRow, skip: Int, limit: Int): List<com.fetch.tv.domain.model.MetaPreview> =
        when (val source = row.source) {
            is FilterRowSource.ServerLibrary ->
                servers.filtered(slot, source.accountId, source.libraryId, row.filters, skip, limit) ?: error(FILTER_ROW_GONE)
            is FilterRowSource.AddonCatalog -> {
                val addon = installed[source.addonId] ?: error(FILTER_ROW_GONE)
                val descriptor = addon.catalogs.firstOrNull { it.apiType == source.type && it.id == source.catalogId } ?: error(FILTER_ROW_GONE)
                val base = descriptor.requiredBrowseExtraArgs() ?: emptyMap()
                val genre = row.filters.genre
                val extra = if (genre == null) base else base.filterKeys { !it.equals(GENRE_EXTRA, ignoreCase = true) } + (GENRE_EXTRA to genre)
                addons.catalog(addon, descriptor, skip = skip, extra = extra)
            }
        }

    /** [row]'s Home row, or null when its source is gone, it failed or is slow, or it has nothing. */
    private suspend fun filterRowRow(slot: Int, row: FilterRow): CatalogRow? {
        val type = when (val source = row.source) {
            is FilterRowSource.AddonCatalog -> source.type
            is FilterRowSource.ServerLibrary -> servers.enabled(slot).firstOrNull { it.id == source.accountId }
                ?.libraries?.firstOrNull { it.id == source.libraryId && it.selected }?.type ?: return null
        }
        val items = try {
            withTimeoutOrNull(ROW_TIMEOUT_MS) { filterRowPage(slot, row, 0, FILTER_ROW_SIZE) }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }.let { parental.filter(it, limits()) { item -> item.toRef() } }
        val shownItems = shownTitles(items, CustomPosterScreens.HOME)
        if (shownItems.isEmpty()) return null
        return CatalogRow(CatalogSummary(FILTER_CATALOG, type, row.id, row.title), row.title, shownItems)
    }

    /** The source a Home row reads, to place filter rows after it; none for a filter row itself. */
    private fun sourceOfRow(row: CatalogRow): FilterRowSource? = when (row.catalog.addonId) {
        FILTER_CATALOG -> null
        SERVER_CATALOG -> row.catalog.id.split('|', limit = 2).takeIf { it.size == 2 }?.let { FilterRowSource.ServerLibrary(it[0], it[1]) }
        else -> FilterRowSource.AddonCatalog(row.catalog.addonId, row.catalog.type, row.catalog.id)
    }

    // --- Browsing ---

    /**
     * One page of [catalog]; [skip] is how many titles earlier pages held as the catalog sent
     * them, before the profile's limits hid any: the page's [CatalogPage.fetched] adds to it.
     * [genre] narrows it to one of its [catalogGenres] (null for the catalog as Home shows it), as
     * the Android TV's See all loads a genre: the other extras it is browsed with stay, the genre
     * replaces its own.
     */
    fun catalog(catalog: CatalogSummary, skip: Int, genre: String?, completion: (CatalogPage?, String?) -> Unit): FetchRequest = run(completion) {
        val page = if (catalog.addonId == FILTER_CATALOG) {
            val row = savedFilterRows().firstOrNull { it.id == catalog.id } ?: error(FILTER_ROW_GONE)
            if (skip > 0 && FilterRows.isOnePage(row)) emptyList() else filterRowPage(currentSlot, row, skip, SERVER_PAGE)
        } else if (catalog.addonId == SERVER_CATALOG) {
            val (accountId, libId) = catalog.id.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            servers.browse(currentSlot, accountId, libId, skip, SERVER_PAGE) ?: error("That library is no longer picked")
        } else {
            val (addon, descriptor) = find(catalog)
            val base = descriptor.requiredBrowseExtraArgs() ?: emptyMap()
            val extra = if (genre == null) base else base.filterKeys { !it.equals(GENRE_EXTRA, ignoreCase = true) } + (GENRE_EXTRA to genre)
            addons.catalog(addon, descriptor, skip = skip, extra = extra)
        }
        val titles = shownTitles(parental.filter(page, limits()) { it.toRef() }, CustomPosterScreens.HOME)
        if (catalog.addonId != FILTER_CATALOG && catalog.addonId != SERVER_CATALOG) noteOrigin(catalog.addonId, titles)
        CatalogPage(titles, fetched = page.size)
    }

    /**
     * The genres [catalog] can be narrowed to, as its addon declares them (none for a media
     * server's library, or an addon that declares none), for View all's Genre menu.
     */
    fun catalogGenres(catalog: CatalogSummary): CatalogGenres {
        val none = CatalogGenres(emptyList(), required = false, homeGenre = null)
        if (catalog.addonId == SERVER_CATALOG || catalog.addonId == FILTER_CATALOG) return none
        val descriptor = runCatching { find(catalog).second }.getOrNull() ?: return none
        val extra = descriptor.extra.firstOrNull { it.name.equals(GENRE_EXTRA, ignoreCase = true) }
        val options = extra?.options.orEmpty()
            .filterNot { it.isBlank() || it.trim().equals("none", ignoreCase = true) }
            .distinctBy { it.trim().lowercase() }
        if (options.isEmpty()) return none
        val required = descriptor.requiresExtra(GENRE_EXTRA)
        val home = if (required) descriptor.requiredBrowseExtraArgs()?.entries?.firstOrNull { it.key.equals(GENRE_EXTRA, ignoreCase = true) }?.value else null
        return CatalogGenres(options, required, home)
    }

    // --- Ambient Mode ---

    private fun ambientPath(slot: Int = currentSlot) = DeviceProfile.folderOf(slot) + AMBIENT_FILE

    private fun storedAmbient(slot: Int = currentSlot): AmbientModeSettings = AmbientModeCodec.decode(files.read(ambientPath(slot)))

    /**
     * Ambient Mode as this profile set it on this Apple TV (the Android TV's `AmbientModeDataStore`,
     * kept on the device, never synced): on unless turned off, after five idle minutes, the
     * artwork slideshow unless the clock was picked. Off for a Simple profile, as Home is kept
     * plain there.
     */
    fun ambientSettings(): AmbientSettingsSummary = storedAmbient().let {
        AmbientSettingsSummary(
            enabled = it.enabled && !isSimpleProfile,
            timeoutMinutes = it.timeoutMinutes,
            catalogKeys = it.catalogKeys,
            clock = it.face == AmbientFace.CLOCK,
        )
    }

    /** The idle times the picker offers, in minutes. */
    val ambientTimeoutOptions: List<Int> get() = AmbientModeSettings.TIMEOUT_OPTIONS_MINUTES

    /** How many catalogs the slideshow can draw from. */
    val ambientMaxCatalogs: Int get() = AmbientModeSettings.MAX_CATALOGS

    /** Keeps Ambient Mode's settings for this profile on this Apple TV. */
    fun saveAmbientSettings(enabled: Boolean, timeoutMinutes: Int, catalogKeys: List<String>, clock: Boolean) {
        val settings = AmbientModeSettings(
            enabled = enabled,
            timeoutMinutes = timeoutMinutes.takeIf { it in AmbientModeSettings.TIMEOUT_OPTIONS_MINUTES } ?: AmbientModeSettings.DEFAULT_TIMEOUT_MINUTES,
            catalogKeys = catalogKeys.distinct().take(AmbientModeSettings.MAX_CATALOGS),
            face = if (clock) AmbientFace.CLOCK else AmbientFace.ARTWORK,
        )
        files.write(ambientPath(), AmbientModeCodec.encode(settings))
    }

    /** The installed addons' catalogs the slideshow can draw from: those that need no choice to browse. */
    fun ambientCatalogs(): List<AmbientCatalogSummary> = ambientSources().map { (key, pair) ->
        AmbientCatalogSummary(key, pair.second.name, pair.first.displayName)
    }

    private fun ambientSources(): List<Pair<String, Pair<Addon, CatalogDescriptor>>> = installed.values.flatMap { addon ->
        addon.catalogs
            .filter { !it.isSearchOnlyCatalog() && it.requiredBrowseExtraArgs() != null }
            .map { catalogRowLegacyKey(addon.id, it.apiType, it.id) to (addon to it) }
    }

    /**
     * The slideshow's titles, as the Android TV's `AmbientSlideLoader`: the chosen catalogs (else
     * Home's first), a shuffled sample of each taken in turn, each once, with a backdrop, shuffled.
     * The profile's parental limits and Hide unreleased apply.
     */
    fun ambientSlides(completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val sources = ambientSources().toMap()
        val homeFirst = browsable().firstOrNull()?.let { (addon, descriptor) -> catalogRowLegacyKey(addon.id, descriptor.apiType, descriptor.id) }
        val chosen = AmbientSlides.chosen(storedAmbient().catalogKeys, sources.keys.toSet(), homeFirst).mapNotNull { sources[it] }
        val rows = coroutineScope {
            chosen.map { (addon, descriptor) ->
                async {
                    val page = runCatching { addons.catalog(addon, descriptor, extra = descriptor.requiredBrowseExtraArgs() ?: emptyMap()) }
                        .getOrDefault(emptyList())
                    shownTitles(parental.filter(page, limits()) { it.toRef() }, CustomPosterScreens.HOME)
                        .shuffled().take(AmbientSlides.ITEMS_PER_CATALOG)
                }
            }.awaitAll()
        }
        AmbientSlides.pick(rows, key = { "${it.type}:${it.id}" }, hasBackdrop = { !it.background.isNullOrBlank() }).shuffled()
    }

    // --- Check everything ---
    //
    // Settings › Check everything, as on the Android TV: one row per thing that can quietly stop
    // Fetch working. The website sync, storage and clock rows are read by the app (AddonStore,
    // the file system, a server's Date header); the rules for them are DeviceChecks'.

    /** Each addon's name by id whose manifest didn't answer at the last [checkSources]. */
    private var failingSources: Map<String, Boolean> = emptyMap()

    /**
     * Asks every installed addon for its manifest again, all at once, each for up to ten seconds.
     * [SourcesCheckSummary.failing] lists those that didn't answer, in the addon list's order.
     */
    fun checkSources(completion: (SourcesCheckSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val list = installed.values.toList()
        val answered = coroutineScope {
            list.map { addon ->
                async {
                    val url = installedUrls[addon.id] ?: addon.baseUrl
                    addon.id to (withTimeoutOrNull(SOURCE_CHECK_TIMEOUT_MS) { runCatching { addons.fetchAddon(url) }.isSuccess } ?: false)
                }
            }.awaitAll()
        }.toMap()
        if (slot == currentSlot) failingSources = answered.mapValues { !it.value }
        SourcesCheckSummary(list.size, list.filter { answered[it.id] == false }.map { it.displayName })
    }

    /** Asks each turned-on media server for its libraries; [ServerCheckSummary.ok] false for those that don't answer. */
    fun checkMediaServers(completion: (List<ServerCheckSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        coroutineScope {
            servers.enabled(slot).map { server ->
                async {
                    val ok = withTimeoutOrNull(SOURCE_CHECK_TIMEOUT_MS) { runCatching { servers.refreshLibraries(slot, server.id) != null }.getOrDefault(false) } ?: false
                    ServerCheckSummary(server.name, ok)
                }
            }.awaitAll()
        }
    }

    /**
     * Asks each tracker this profile is signed in to whether the sign-in still works.
     * [TrackerCheckSummary.status] is one of [TRACKER_CHECK_OK], [TRACKER_CHECK_SIGNED_OUT] and
     * [TRACKER_CHECK_UNREACHABLE].
     */
    fun checkTrackers(completion: (List<TrackerCheckSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        coroutineScope {
            listOf(trakt, simkl, mdbList, aniList, mal).map { link ->
                async {
                    val status = withTimeoutOrNull(SOURCE_CHECK_TIMEOUT_MS) { link.check(slot) } ?: if (link.account(slot) != null) TrackerCheck.UNREACHABLE else null
                    status?.let {
                        TrackerCheckSummary(
                            link.service,
                            when (it) {
                                TrackerCheck.OK -> TRACKER_CHECK_OK
                                TrackerCheck.SIGNED_OUT -> TRACKER_CHECK_SIGNED_OUT
                                TrackerCheck.UNREACHABLE -> TRACKER_CHECK_UNREACHABLE
                            },
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /**
     * The clock row from a server's Date header ([serverDateMs]), read at [deviceNowMs] after a
     * request that took [roundTripMs]. [ClockCheckSummary.skewMs] is 0 when the clock is right.
     */
    fun clockCheck(deviceNowMs: Long, serverDateMs: Long, roundTripMs: Long): ClockCheckSummary {
        val skew = DeviceChecks.clockSkewMs(deviceNowMs, serverDateMs, roundTripMs)
        val amount = DeviceChecks.skewAmount(skew)
        return ClockCheckSummary(
            skewMs = skew,
            amount = amount.value,
            unit = when (amount.unit) {
                SkewUnit.MINUTES -> "minutes"
                SkewUnit.HOURS -> "hours"
                SkewUnit.DAYS -> "days"
            },
        )
    }

    /** Whether [freeBytes] left on the Apple TV is too little for caches and saved progress. */
    fun isStorageLow(freeBytes: Long): Boolean = DeviceChecks.isStorageLow(freeBytes)

    // --- Ask a helper ---
    //
    // Get help, on Check everything: the paired website gives a short code, and whoever types it
    // there sees this Apple TV's report and may change the open profile's settings and addons for
    // up to an hour (the Android TV's HelpSessionController). The app polls [helpSession] and
    // syncs when [HelpSessionSummary.changedAt] moves.

    private fun helpReport(rows: List<HelpReportRowSummary>, appVersion: String) = WebsiteHelpReport(
        rows = rows.map { WebsiteHelpReportRow(it.key, it.tone, it.title, it.detail) },
        addons = installed.values.map { addon ->
            WebsiteHelpReportAddon(
                name = addon.displayName,
                enabled = true,
                status = when (failingSources[addon.id]) {
                    true -> "failing"
                    false -> "ok"
                    null -> "unknown"
                },
                manifestUrl = installedUrls[addon.id],
            )
        },
        appVersion = appVersion,
    )

    /** Whether Get help can be offered: it needs the Fetch website. */
    val helpAvailable: Boolean get() = account.isPaired

    /** Asks the website for a code for the open profile, sending Check everything's [rows] with it. */
    fun startHelp(rows: List<HelpReportRowSummary>, appVersion: String, completion: (HelpSessionSummary?, String?) -> Unit): FetchRequest =
        run(completion) {
            check(account.isPaired) { "Sign in to your Fetch website to get help" }
            val token = account.knownProfileId(currentSlot)?.let { account.profileToken(it) }
            val started = account.client.startHelp(currentSlot, helpReport(rows, appVersion), token)
            HelpSessionSummary(
                open = true,
                code = started.code,
                helpUrl = started.helpUrl,
                helperName = started.helper?.name,
                expiresAt = started.expiresAt,
                changedAt = null,
                pollIntervalSec = started.pollIntervalSec.coerceIn(HELP_MIN_POLL_SEC, HELP_MAX_POLL_SEC),
            )
        }

    /** The open session as the website has it now; [HelpSessionSummary.open] false once it ended. */
    fun helpSession(completion: (HelpSessionSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val session = account.client.helpSession()
        HelpSessionSummary(
            open = session != null,
            code = null,
            helpUrl = null,
            helperName = session?.helper?.name,
            expiresAt = session?.expiresAt,
            changedAt = session?.changedAt,
            pollIntervalSec = (session?.pollIntervalSec ?: HELP_MIN_POLL_SEC).coerceIn(HELP_MIN_POLL_SEC, HELP_MAX_POLL_SEC),
        )
    }

    /** Sends Check everything's newest [rows] to the helper's page. */
    fun sendHelpReport(rows: List<HelpReportRowSummary>, appVersion: String, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) {
            account.client.putHelpReport(helpReport(rows, appVersion))
            true
        }

    /** Stop: the helper can't change anything from now on. */
    fun stopHelp(completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        account.client.stopHelp()
        true
    }

    // --- Theme ---
    //
    // Settings › Theme, kept for each profile on this Apple TV as the Android TV keeps it on the TV
    // (never synced): a built-in theme or Custom with three colours of the person's own.

    private fun themePath(slot: Int = currentSlot) = DeviceProfile.folderOf(slot) + THEME_FILE

    private fun storedTheme(slot: Int = currentSlot): ThemeSelection {
        val stored = runCatching { Json.decodeFromString(StoredTheme.serializer(), files.read(themePath(slot)) ?: return ThemeSelection()) }.getOrNull()
            ?: return ThemeSelection()
        return ThemeSelection(
            theme = AppTheme.fromStoredName(stored.theme),
            customColors = CustomThemeColors.decode(stored.custom),
            hasSavedCustomColors = stored.custom != null,
        )
    }

    /** The themes the picker lists, by [AppTheme] name, in its order: Custom, Fetch, White, then the accents. */
    val themeNames: List<String> get() = availableAppThemes().map { it.name }

    /** The open profile's theme and Custom colours; Custom starts as one colour until some are saved. */
    fun themeSettings(): ThemeSettingsSummary = storedTheme().let { selection ->
        val custom = if (selection.hasSavedCustomColors) selection.customColors else CustomThemeColors.solid(CustomThemeColors.Default.second)
        ThemeSettingsSummary(resolveAppTheme(selection.theme).name, custom.colors.map(::formatHexColor))
    }

    /**
     * How [theme] (an [AppTheme] name) draws; [customColors] are Custom's three as "#RRGGBB", read
     * only for Custom. Unknown names draw as Fetch.
     */
    fun themeLook(theme: String, customColors: List<String>): ThemeLookSummary {
        val resolved = AppTheme.fromStoredName(theme) ?: DEFAULT_APP_THEME
        if (resolved == AppTheme.CUSTOM) {
            val look = CustomThemeLook.of(customColorsOf(customColors))
            return ThemeLookSummary(
                accent = formatHexColor(look.accent),
                label = formatHexColor(look.label),
                background = formatHexColor(look.background),
                card = formatHexColor(look.card),
                focus = formatHexColor(look.focus),
                gradient = look.gradient.map(::formatHexColor),
                adjusted = look.adjusted,
                meetsContrast = look.meetsContrast,
            )
        }
        val palette = BrandPalette.theme(resolved)
        fun hex(argb: Long) = formatHexColor((argb and 0xFFFFFF).toInt())
        return ThemeLookSummary(
            accent = hex(palette.accent),
            label = hex(palette.onAccent),
            background = hex(palette.background),
            card = hex(palette.backgroundCard),
            focus = hex(palette.focusBackground),
            gradient = listOf(hex(palette.accent)),
            adjusted = false,
            meetsContrast = true,
        )
    }

    /** The open profile's theme as it draws now. */
    fun currentThemeLook(): ThemeLookSummary = themeSettings().let { themeLook(it.theme, it.customColors) }

    /** The swatches the Custom editor offers, as "#RRGGBB" (the Android TV's). */
    val themeSwatches: List<String> get() = THEME_SWATCHES.map(::formatHexColor)

    /**
     * Keeps [theme] for the open profile on this Apple TV, with [customColors] when it is Custom.
     * Null when saved; the reason otherwise (Custom colours whose labels wouldn't read).
     */
    fun saveTheme(theme: String, customColors: List<String>): String? {
        val resolved = AppTheme.fromStoredName(theme) ?: return "Unknown theme"
        val previous = storedTheme()
        val custom = if (resolved == AppTheme.CUSTOM) {
            val colors = customColorsOf(customColors)
            if (!CustomThemeLook.of(colors).meetsContrast) return CUSTOM_THEME_LOW_CONTRAST
            colors.encode()
        } else {
            previous.customColors.takeIf { previous.hasSavedCustomColors }?.encode()
        }
        files.write(themePath(), Json.encodeToString(StoredTheme.serializer(), StoredTheme(resolved.name, custom)))
        return null
    }

    private fun customColorsOf(hex: List<String>): CustomThemeColors {
        val parsed = hex.mapNotNull(::parseHexColor)
        return if (parsed.size == 3) CustomThemeColors(parsed[0], parsed[1], parsed[2]) else CustomThemeColors.Default
    }

    // --- Settings search ---

    /**
     * Settings search, with the matcher the Android TV and desktop use (#899): every word of
     * [query] in an entry's title, English title, place or keywords, ignoring case and accents,
     * best first. The app lists its own rows; this only ranks them.
     */
    fun searchSettings(query: String, entries: List<SettingsSearchEntry>): List<SettingsSearchEntry> =
        SettingsSearchMatcher.search(
            query,
            entries.map { SettingsSearchCandidate(it, listOf(it.title, it.englishTitle).distinct(), listOf(it.place), it.keywords) },
        )

    // --- Discover ---

    private val tmdbDiscover = TmdbDiscover(http, { providerKey(FetchProviderKeys.TMDB) })

    /** IMDb ids of TMDB titles, by [approvalTypeKey] of the TMDB id; null when TMDB has none. */
    private val imdbIdsOfTmdb = HashMap<String, String?>()

    /** The TMDB language Discover browses movies and series in, or null while it uses the addons' catalogs. */
    private fun discoverTmdbLanguage(): String? {
        if (!tmdbDiscover.isConfigured) return null
        val synced = SyncedTmdbDiscover.of(syncedJson() ?: return null)
        return if (synced.enabled) TmdbTrailers.normalizeLanguage(synced.language) else null
    }

    private fun viaTmdb(type: String) = type in DISCOVER_TMDB_TYPES && discoverTmdbLanguage() != null

    /** Every catalog Discover can page through (not search-only ones), with its addon. */
    private fun discoverCatalogs(): List<Pair<Addon, CatalogDescriptor>> = installed.values.flatMap { addon ->
        addon.catalogs.filter { !it.isSearchOnlyCatalog() }.map { addon to it }
    }

    private fun discoverMemory(): DiscoverMemory =
        DiscoverMemory.decode(files.read(DeviceProfile.folderOf(currentSlot) + DISCOVER_FILE), bestMatchOwner(currentSlot))

    /** The type Discover last browsed on this profile, as the Android TV opens on it; null at first. */
    fun discoverLastType(): String? = discoverMemory().type

    /**
     * [type]'s Discover filters as last chosen on this profile (Hide watched on when never
     * chosen), as the Android TV keeps them per type; null when none were saved for it. The
     * caller drops a genre or filter the type's setup no longer offers.
     */
    fun savedDiscoverQuery(type: String): DiscoverQuery? {
        val saved = discoverMemory().filtersOf(type) ?: return null
        return DiscoverQuery(
            type = type,
            genre = saved.genre,
            year = saved.year?.let { DiscoverYear.of(it) },
            minRating = saved.minRating ?: 0,
            sort = saved.sortValue.ordinal,
            hideWatched = saved.hideWatched ?: true
        )
    }

    /** Keeps [query] as Discover's view on this profile: its type, and that type's filters. */
    fun rememberDiscover(query: DiscoverQuery) {
        if (query.type.isBlank()) return
        val filters = DiscoverFilters(query.year?.toRange(), query.minRating.takeIf { it > 0 }, query.sortValue, query.hideWatched)
        val memory = discoverMemory().with(query.type, SavedDiscoverFilters.of(query.genre, filters))
        files.write(DeviceProfile.folderOf(currentSlot) + DISCOVER_FILE, DiscoverMemory.encode(memory, bestMatchOwner(currentSlot)))
    }

    /** The content types Discover can browse: movies and series first, then the rest as the addons list them. */
    fun discoverTypes(): List<String> {
        val types = discoverCatalogs().map { it.second.apiType }.distinct() +
            (if (discoverTmdbLanguage() != null) DISCOVER_TMDB_TYPES else emptyList())
        val preferred = DISCOVER_TMDB_TYPES.filter { it in types }
        return (preferred + types).distinct()
    }

    private fun genresOf(descriptor: CatalogDescriptor): List<String> =
        descriptor.extra.firstOrNull { it.name.equals(GENRE_EXTRA, ignoreCase = true) }?.options.orEmpty()
            .filterNot { it.isBlank() || it.trim().equals("none", ignoreCase = true) }

    /**
     * What Discover offers for [type]: TMDB's genres, years, ratings and sorts for movies and
     * series with TMDB on, else every genre the type's catalogs list. A TMDB that doesn't answer
     * in a few seconds leaves the addons' catalogs, as on the Android TV.
     */
    fun discoverSetup(type: String, completion: (DiscoverSetup?, String?) -> Unit): FetchRequest = run(completion) {
        val language = discoverTmdbLanguage()
        if (type in DISCOVER_TMDB_TYPES && language != null) {
            val genres = withTimeoutOrNull(DISCOVER_GENRES_TIMEOUT_MS) { tmdbDiscover.genres(type, language) }
            if (genres != null) {
                val year = Clock.System.todayIn(TimeZone.currentSystemDefault()).year
                return@run DiscoverSetup(
                    viaTmdb = true,
                    genres = genres.map { it.first },
                    years = DiscoverRules.yearRanges(year).map { DiscoverYear.of(it) },
                    ratings = DiscoverRules.RATING_THRESHOLDS
                )
            }
        }
        val genres = discoverCatalogs().filter { it.second.apiType == type }
            .flatMap { genresOf(it.second) }
            .distinctBy { it.trim().lowercase() }
        DiscoverSetup(viaTmdb = false, genres = genres, years = emptyList(), ratings = emptyList())
    }

    /**
     * The next Discover page for [query] after [cursor] (null for the first). Movies and series go
     * to TMDB when [discoverSetup] said so; otherwise every catalog of the type that has the genre
     * (or, with none, every one that needs none) is paged at once and merged a title from each at
     * a time. Titles the profile may not see, and watched ones under Hide watched, are left out;
     * a page that loses every title to those is read past, a few at most.
     */
    fun discover(query: DiscoverQuery, cursor: DiscoverCursor?, completion: (DiscoverPage?, String?) -> Unit): FetchRequest = run(completion) {
        val limits = limits()
        val language = discoverTmdbLanguage()
        var next: DiscoverCursor? = cursor
        val shown = ArrayList<MetaSummary>()
        var rounds = 0
        val first = cursor == null
        while (rounds < DISCOVER_FILL_ROUNDS && shown.size < DISCOVER_MIN_RESULTS) {
            val (titles, after) = if (query.type in DISCOVER_TMDB_TYPES && language != null) {
                discoverTmdbRound(query, next, language) ?: if (first && rounds == 0) error("TMDB didn't answer") else break
            } else {
                discoverAddonRound(query, next) ?: break
            }
            rounds++
            val allowed = parental.filter(titles, limits) { it.toRef() }
            shown += shownTitles(allowed.filter { !query.hideWatched || !isWatched(progress, it.id, it.rawType) }, CustomPosterScreens.SEARCH)
            next = after
            if (after == null) break
        }
        DiscoverPage(shown.distinctBy { it.id }, next)
    }

    private suspend fun discoverTmdbRound(query: DiscoverQuery, cursor: DiscoverCursor?, language: String): Pair<List<MetaPreview>, DiscoverCursor?>? {
        val page = cursor?.tmdbPage ?: 1
        val genreId = query.genre?.let { genre ->
            (tmdbDiscover.genres(query.type, language) ?: return null)
                .firstOrNull { it.first.equals(genre, ignoreCase = true) }?.second
                // A genre TMDB doesn't list would silently browse everything instead.
                ?: return emptyList<MetaPreview>() to null
        }
        val filters = DiscoverFilters(query.year?.toRange(), query.minRating.takeIf { it > 0 }, query.sortValue, query.hideWatched)
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
        val result = tmdbDiscover.page(query.type, genreId, filters, page, language, today) ?: return null
        val semaphore = Semaphore(DISCOVER_LOOKUPS)
        val titles = coroutineScope {
            result.titles.map { title ->
                async {
                    // Titles go by their IMDb id when TMDB has one, as the addons' do, so watched
                    // and progress find them; a failed lookup keeps the TMDB id, which the page opens.
                    val imdb = semaphore.withPermit { imdbOfTmdb(title.id, title.type) }
                    MetaPreview(
                        id = imdb ?: "tmdb:${title.id}",
                        type = ContentType.fromString(title.type),
                        rawType = title.type,
                        name = title.title,
                        poster = title.poster,
                        posterShape = PosterShape.POSTER,
                        background = null,
                        logo = null,
                        description = null,
                        releaseInfo = title.year?.toString(),
                        imdbRating = null,
                        genres = emptyList(),
                        imdbId = imdb
                    )
                }
            }.awaitAll()
        }
        return titles to (if (result.hasMore) DiscoverCursor(page + 1, emptyList()) else null)
    }

    private suspend fun imdbOfTmdb(id: Int, type: String): String? {
        val key = approvalTypeKey(type, id.toString())
        if (key in imdbIdsOfTmdb) return imdbIdsOfTmdb[key]
        return try {
            people.imdbId(id, type).also { imdbIdsOfTmdb[key] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** One page from each addon catalog still paging, merged; null when none has more. */
    private suspend fun discoverAddonRound(query: DiscoverQuery, cursor: DiscoverCursor?): Pair<List<MetaPreview>, DiscoverCursor?>? {
        val sources = cursor?.sources ?: discoverSources(query.type, query.genre).map { (addon, descriptor) ->
            DiscoverSource(addon.id, descriptor.apiType, descriptor.id, 0, true)
        }
        val active = sources.filter { it.hasMore }
        if (active.isEmpty()) return null
        val pages = coroutineScope {
            active.map { source ->
                async {
                    val addon = installed[source.addonId]
                    val descriptor = addon?.catalogs?.firstOrNull { it.apiType == source.type && it.id == source.catalogId }
                    if (addon == null || descriptor == null) return@async null
                    try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) {
                            addons.catalog(addon, descriptor, skip = source.skip, extra = discoverExtra(descriptor, query.genre))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        val after = sources.map { source ->
            val index = active.indexOf(source)
            if (index < 0) return@map source
            val page = pages[index]
            // A catalog that fails, or sends an empty page, is done.
            DiscoverSource(source.addonId, source.type, source.catalogId, source.skip + (page?.size ?: 0), !page.isNullOrEmpty())
        }
        val merged = DiscoverRules.interleave(pages.map { it.orEmpty() })
        return merged to (if (after.any { it.hasMore }) DiscoverCursor(0, after) else null)
    }

    /**
     * The catalogs a Discover query asks: with a genre, those that list it; without one, every
     * catalog that needs no genre, and only when there are none, the others on their own default.
     */
    private fun discoverSources(type: String, genre: String?): List<Pair<Addon, CatalogDescriptor>> {
        val ofType = discoverCatalogs().filter { it.second.apiType == type }
        if (!genre.isNullOrBlank()) return ofType.filter { (_, d) -> genresOf(d).any { it.equals(genre, ignoreCase = true) } }
        val browsable = ofType.filter { it.second.requiredBrowseExtraArgs()?.isEmpty() == true }
        return browsable.ifEmpty { ofType.filter { it.second.requiredBrowseExtraArgs() != null } }
    }

    private fun discoverExtra(descriptor: CatalogDescriptor, genre: String?): Map<String, String> {
        val base = descriptor.requiredBrowseExtraArgs() ?: emptyMap()
        if (genre.isNullOrBlank()) return base
        val spelled = genresOf(descriptor).firstOrNull { it.equals(genre, ignoreCase = true) } ?: genre
        return base.filterKeys { !it.equals(GENRE_EXTRA, ignoreCase = true) } + (GENRE_EXTRA to spelled)
    }

    /**
     * Discover's Trending shelf for [type]: the first page of the first addon catalog of the type
     * whose id or name says popular or trending and that needs no genre; none when no addon has one.
     */
    fun discoverTrending(type: String, hideWatched: Boolean, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val (addon, descriptor) = discoverCatalogs().firstOrNull { (_, d) ->
            d.apiType == type && d.requiredBrowseExtraArgs()?.isEmpty() == true && DiscoverRules.isTrending(d.id, d.name)
        } ?: return@run emptyList()
        val page = withTimeoutOrNull(ROW_TIMEOUT_MS) { addons.catalog(addon, descriptor, extra = emptyMap()) }.orEmpty()
        parental.filter(page, limits()) { it.toRef() }
            .filter { !hideWatched || !isWatched(progress, it.id, it.rawType) }
            .distinctBy { it.id }
            .let { shownTitles(it, CustomPosterScreens.SEARCH) }
            .take(DiscoverRules.SHELF_SIZE)
    }

    /**
     * Home's rows: the first page of every catalog that can be browsed without picking a
     * filter, in addon order, or as the profile's Home layout on the website orders, names and
     * hides them. A catalog that fails or is slow is left out, not an error.
     */
    fun home(completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val layout = layout()
        val arranged = DeviceHomeRows.arrange(
            browsable(),
            key = { (addon, descriptor) -> DeviceHomeRows.addonRowKey(addon.id, descriptor.apiType, descriptor.id) },
            layout = account.homeLayout(currentSlot),
            followAddonsOrder = layout.followAddonsOrder,
        )
        val titles = arranged.associate { (row, title) -> row to title }
        val slot = currentSlot
        val filterRows = savedFilterRows(slot).filter { it.source is FilterRowSource.AddonCatalog }
        coroutineScope {
            val extras = filterRows.map { row -> async { filterRowRow(slot, row)?.let { row.source to it } } }
            val base = rows(arranged.map { it.first }, titles, CustomPosterScreens.HOME, layout) { addon, descriptor ->
                addons.catalog(addon, descriptor, extra = descriptor.requiredBrowseExtraArgs() ?: emptyMap())
            }
            FilterRows.placed(base, extras.awaitAll().filterNotNull(), ::sourceOfRow)
        }
    }

    /** [query] in every catalog that takes a search, one row per catalog that found something. */
    fun search(query: String, completion: (List<CatalogRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val searchable = installed.values.flatMap { addon ->
            addon.catalogs.filter { it.supportsExtra("search") }.map { addon to it }
        }
        rows(searchable, screen = CustomPosterScreens.SEARCH, search = true) { addon, descriptor -> addons.search(addon, descriptor, query.trim()) }
    }

    // --- Search, as the Android TV's: merged results, people, suggestions, recent searches ---

    /** Every installed addon catalog that takes a search, in addon order. */
    private fun searchCatalogs(): List<Pair<Addon, CatalogDescriptor>> =
        installed.values.flatMap { addon -> addon.catalogs.filter { it.supportsExtra("search") }.map { addon to it } }

    /**
     * [query] in every catalog that takes a search, kept for [arrangeSearch] to merge into the
     * Android TV's Search: a top result and one row per type, each title once. A catalog that
     * fails or is slow is left out. With the keys of the profile's saved titles (its lists on the
     * website, Trakt, Simkl and MDBList, as last read) for "In my library".
     */
    fun searchResults(query: String, completion: (SearchResultsSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val text = query.trim()
        val catalogs = searchCatalogs()
        val limits = limits()
        coroutineScope {
            val library = async { savedTitleKeys() }
            val rows = catalogs.map { (addon, descriptor) ->
                async {
                    val items = try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) { addons.search(addon, descriptor, text) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    com.fetch.tv.domain.model.CatalogRow(
                        addonId = addon.id,
                        addonName = addon.displayName,
                        addonBaseUrl = addon.baseUrl,
                        catalogId = descriptor.id,
                        catalogName = descriptor.name,
                        type = descriptor.type,
                        rawType = descriptor.apiType,
                        items = parental.filter(items, limits) { item -> item.toRef() },
                        hasMore = false
                    )
                }
            }.awaitAll()
            // A title several addons found opens from the first of them.
            rows.asReversed().forEach { row -> row.items.forEach { titleOrigins[it.id] = row.addonId } }
            val serverRows = serverSearchRows(text, limits)
            SearchResultsSummary(text, rows + serverRows.awaitAll().filterNotNull(), library.await(), catalogs.size + serverRows.size)
        }
    }

    /**
     * A search of each picked library of the open profile's enabled media servers, as the Android
     * TV searches them beside its addons: a row per library, marked as a server's
     * ([com.fetch.tv.domain.search.SERVER_BASE_URL_PREFIX]) so the merger folds its titles into
     * the addons' on their IMDb ids and names it as its source. A server that fails or is slow
     * adds nothing, as an addon doesn't.
     */
    private fun CoroutineScope.serverSearchRows(text: String, limits: ProfileLimits) = servers.enabled(currentSlot).flatMap { account ->
        val slot = currentSlot
        account.libraries.filter { it.selected && (it.type == "movie" || it.type == "series") }.map { lib ->
            async {
                val items = try {
                    withTimeoutOrNull(ROW_TIMEOUT_MS) { servers.search(slot, account.id, lib.id, text) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (items.isEmpty()) null
                else com.fetch.tv.domain.model.CatalogRow(
                    addonId = SERVER_CATALOG,
                    addonName = servers.label(account),
                    addonBaseUrl = com.fetch.tv.domain.search.SERVER_BASE_URL_PREFIX + account.id,
                    catalogId = "${account.id}|${lib.id}",
                    catalogName = lib.name,
                    type = com.fetch.tv.domain.model.ContentType.fromString(lib.type),
                    rawType = lib.type,
                    items = parental.filter(items, limits) { item -> item.toRef() },
                    hasMore = false
                )
            }
        }
    }

    /**
     * [results] merged as the Android TV's Search shows them under [filter] ([SearchFilters]):
     * the best match first, then a row each for movies, shows and any other type, ranked by how
     * closely the title matches, how many addons found it and where they put it
     * ([com.fetch.tv.domain.search.SearchResultMerger]). Titles as Search shows them (custom
     * posters, unreleased ones hidden when the profile hides them).
     */
    fun arrangeSearch(results: SearchResultsSummary, filter: String): SearchArrangement {
        val layout = layout()
        val merger = com.fetch.tv.domain.search.SearchResultMerger
        val isInLibrary = { item: com.fetch.tv.domain.model.MetaPreview -> com.fetch.tv.domain.search.isLibraryItem(item, results.libraryKeys) }
        val all = merger.merge(results.rows, results.query, rowTitle = ::searchRowTitle)
        val merged = if (filter == SearchFilters.ALL) all
        else merger.merge(results.rows, results.query, SearchFilters.of(filter), isInLibrary, ::searchRowTitle)
        val rows = merged.rows.mapNotNull { row ->
            val items = shownTitles(row.items, CustomPosterScreens.SEARCH, layout)
            if (items.isEmpty()) null
            else CatalogRow(CatalogSummary(row.addonId, row.apiType, row.catalogId, row.catalogName), row.catalogName, items)
        }
        val top = merged.topResult?.let { shownTitles(listOf(it.item), CustomPosterScreens.SEARCH, layout).firstOrNull() }
        val typeKeys = all.rows.mapTo(HashSet()) { it.catalogId }
        return SearchArrangement(
            topResult = top,
            topSources = if (top == null) emptyList() else merged.topResult?.addonNames.orEmpty().filter { it.isNotBlank() }.distinct(),
            rows = rows,
            filters = com.fetch.tv.domain.search.availableTypeFilters(typeKeys, results.hasLibrary).map(SearchFilters::keyOf)
        )
    }

    /**
     * The keys ([com.fetch.tv.domain.search.libraryIdSet]) of the titles on the open profile's
     * lists: the website's (while paired) and Trakt's, Simkl's and MDBList's (while connected), as
     * last read. A source that can't be read in time is left out.
     */
    private suspend fun savedTitleKeys(): Set<String> = coroutineScope {
        val slot = currentSlot
        fun <T> soon(block: suspend () -> List<T>) = async { withTimeoutOrNull(LIBRARY_KEYS_TIMEOUT_MS) { orNone(block) }.orEmpty() }
        val website = soon {
            if (account.knownProfileId(slot) == null) emptyList()
            else websiteShelf().second.lists.flatMap { (_, items) -> items.map { com.fetch.tv.domain.search.LibraryIds(it.imdbId, if (TmdbCertifications.isSeries(it.type)) "series" else "movie") } }
        }
        val trakt = soon {
            traktShelf.get(force = false)?.let { shelf -> (shelf.watchlist + shelf.lists.flatMap { it.second }).map { it.libraryIds() } }.orEmpty()
        }
        val simkl = soon { simklShelf.get(force = false)?.byStatus?.values?.flatten()?.map { it.libraryIds() }.orEmpty() }
        val mdb = soon {
            mdbListShelf.get(force = false)?.without(hiddenMdbLists())?.let { shelf ->
                (shelf.watchlist + shelf.lists.flatMap { it.second }).mapNotNull { item ->
                    item.imdb?.let { com.fetch.tv.domain.search.LibraryIds(it, if (item.type == "movie") "movie" else "series", tmdbId = item.tmdb?.toInt()) }
                }
            }.orEmpty()
        }
        com.fetch.tv.domain.search.libraryIdSet(website.await() + trakt.await() + simkl.await() + mdb.await())
    }

    private fun com.fetch.tv.data.tracking.RemoteListItem.libraryIds() =
        com.fetch.tv.domain.search.LibraryIds(imdbId, if (type == TrackedItem.TYPE_MOVIE) "movie" else "series")

    /**
     * People TMDB finds as [query], for Search's People row, each opening their cast page; none
     * when the profile has no TMDB (it comes from the website) or has it off.
     */
    fun searchPeople(query: String, completion: (List<PersonHitSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = tmdbSettings()
        if (!people.isConfigured || !settings.enabled || query.trim().length < SearchHistory.MIN_QUERY_LENGTH) return@run emptyList()
        people.search(query, settings.language.ifBlank { "en" }).map { hit ->
            PersonHitSummary(hit.id, hit.name, hit.photo, hit.knownFor.joinToString(", ").ifEmpty { null }, hit.preferCrew)
        }
    }

    /**
     * Completions for what is typed, as the Android TV's search field offers them: titles from the
     * first searchable addon's catalogs that match [query], best match first
     * ([com.fetch.tv.domain.search.SearchSuggestions]), without what the profile may not see or
     * said it isn't interested in.
     */
    fun searchSuggestions(query: String, completion: (List<String>?, String?) -> Unit): FetchRequest = run(completion) {
        val text = query.trim()
        if (text.length < SearchHistory.MIN_QUERY_LENGTH) return@run emptyList()
        val catalogs = searchCatalogs()
        val first = catalogs.firstOrNull()?.first?.id ?: return@run emptyList()
        val limits = limits()
        val names = coroutineScope {
            catalogs.filter { it.first.id == first }.map { (addon, descriptor) ->
                async {
                    val items = try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) { addons.search(addon, descriptor, text) }.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    visibleSuggestions(shownTitles(parental.filter(items, limits) { it.toRef() }, CustomPosterScreens.SEARCH)).map { it.name }
                }
            }.awaitAll()
        }
        com.fetch.tv.domain.search.SearchSuggestions.ranked(com.fetch.tv.domain.search.SearchSuggestions.interleaved(names), text)
    }

    private fun searchHistoryPath(slot: Int = currentSlot) = DeviceProfile.folderOf(slot) + SearchHistoryFile.FILE

    /** The open profile's recent searches on this Apple TV, newest first. */
    fun recentSearches(): List<String> = SearchHistoryFile.decode(files.read(searchHistoryPath()))

    /** Puts [query] first in the open profile's recent searches (a longer form replaces an earlier one); the searches now. */
    fun rememberSearch(query: String): List<String> {
        if (query.trim().length < SearchHistory.MIN_QUERY_LENGTH) return recentSearches()
        return SearchHistory.add(recentSearches(), query).also { files.write(searchHistoryPath(), SearchHistoryFile.encode(it)) }
    }

    /** Takes [query] out of the open profile's recent searches; the searches now. */
    fun forgetSearch(query: String): List<String> =
        SearchHistory.remove(recentSearches(), query).also { files.write(searchHistoryPath(), SearchHistoryFile.encode(it)) }

    /** Clears the open profile's recent searches. */
    fun clearRecentSearches() = files.write(searchHistoryPath(), null)

    /** The detail page for [id], from the first addon that has it, or from its media server for a title only there. */
    fun meta(type: String, id: String, completion: (MetaDetail?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = withTmdb(loadMeta(type, id))
        tmdbMetas[meta.id] = meta
        meta.toDetail(progress.watched.toSet(), tmdbRating = tmdbRatings[meta.id])
    }

    /**
     * Home's hero details for [id]: the addon's, with TMDB's title, plot, artwork and runtime
     * when the profile uses TMDB on Home (`tmdb_modern_home_enabled`), then [MetaDetail.fromTmdb].
     */
    fun homeMeta(type: String, id: String, completion: (MetaDetail?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = loadMeta(type, id)
        val settings = tmdbSettings()
        val title = if (settings.modernHomeEnabled) tmdbTitleOf(meta, settings) else null
        val shown = TmdbEnrichment.home(meta, title, settings)
        shown.toDetail(progress.watched.toSet(), fromTmdb = shown !== meta)
    }

    // --- TMDB enrichment (the profile's synced `tmdb_settings`) ---

    private val tmdbMetadata = TmdbMetadata(http, { providerKey(FetchProviderKeys.TMDB) })

    /**
     * Title pages as shown, with TMDB's details: only for display. Playback, marks and
     * progress keep the addon's ([metas]), so what syncs is what the addon named it.
     */
    private val tmdbMetas = HashMap<String, Meta>()

    /** TMDB's movie collection of each title page opened, and the title's own TMDB id, by the title's id. */
    private val tmdbTitleCollections = HashMap<String, Pair<Int, Int>>()

    /** The open profile's TMDB settings; TMDB off while unpaired, as the website holds the key. */
    private fun tmdbSettings(): TmdbSettings =
        syncedJson()?.let { SyncedTmdbSettings.of(it) } ?: TmdbSettings()

    /** Runs a TMDB lookup, null when it fails or takes too long: the addon's details then stand. */
    private suspend fun <T> tmdbOrNull(block: suspend () -> T?): T? = try {
        withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun tmdbIdFor(id: String, imdbId: String?, series: Boolean): Int? =
        tmdbMetadata.tmdbId(id, series) ?: imdbId?.takeIf { it != id }?.let { tmdbMetadata.tmdbId(it, series) }

    private suspend fun tmdbTitleOf(meta: Meta, settings: TmdbSettings): TmdbTitle? {
        if (!settings.enabled || !tmdbMetadata.isConfigured || ServerItemRef.isServerId(meta.id)) return null
        val series = TmdbCertifications.isSeries(meta.rawType)
        return tmdbOrNull {
            tmdbIdFor(meta.id, meta.imdbId, series)?.let { tmdbMetadata.title(it, series, settings.language) }
        }
    }

    /** [meta] with TMDB's details as the profile's switches allow ([TmdbEnrichment.detail]). */
    private suspend fun withTmdb(meta: Meta): Meta {
        val settings = tmdbSettings()
        // Read again each time: TMDB switched off, or a lookup that fails, shows no old rating.
        tmdbRatings.remove(meta.id)
        if (!settings.enabled || !tmdbMetadata.isConfigured || ServerItemRef.isServerId(meta.id)) return meta
        val series = TmdbCertifications.isSeries(meta.rawType)
        val found = tmdbOrNull {
            val tmdbId = tmdbIdFor(meta.id, meta.imdbId, series) ?: return@tmdbOrNull null
            coroutineScope {
                val title = async { tmdbMetadata.title(tmdbId, series, settings.language) }
                val episodes = if (series && settings.useEpisodes) async {
                    tmdbMetadata.episodes(tmdbId, meta.videos.mapNotNull { it.season }, settings.language)
                } else null
                title.await() to (episodes?.await() ?: emptyMap())
            }
        } ?: return meta
        val (title, episodes) = found
        val collection = title?.collectionId
        if (collection != null) tmdbTitleCollections[meta.id] = collection to title.tmdbId else tmdbTitleCollections.remove(meta.id)
        // Shown apart from IMDb's, with Basic info on (as on the Android TV).
        val rating = title?.rating?.takeIf { settings.useBasicInfo }
        if (rating != null) tmdbRatings[meta.id] = rating
        return TmdbEnrichment.detail(meta, title, episodes, settings)
    }

    /**
     * The movie collection [id]'s title page belongs to on TMDB ("The Lord of the Rings
     * Collection"), its films in release order, when the profile uses TMDB's collections
     * (`tmdb_use_collections`); no titles when there's none. Needs the page opened through [meta].
     */
    fun titleCollection(id: String, completion: (TitleCollectionSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val none = TitleCollectionSummary("", emptyList(), -1)
        val settings = tmdbSettings()
        val (collectionId, own) = tmdbTitleCollections[id] ?: return@run none
        if (!settings.enabled || !settings.useCollections) return@run none
        val collection = tmdbOrNull { tmdbMetadata.collection(collectionId, settings.language) } ?: return@run none
        val layout = layout()
        val parts = collection.parts.map { MetaSummary("tmdb:${it.id}", "movie", it.title, it.poster, it.released?.take(4), released = it.released) }
        val limits = limits()
        // A parent's approval saved by IMDb id counts for TMDB's id too, as in folders.
        val approvedByImdb = approvedTmdbIds(limits)
        val shown = releasedOnly(
            parental.filter(parts, limits) {
                it.toRef().copy(aliases = listOfNotNull(approvedByImdb[approvalTypeKey(it.type, it.id.removePrefix("tmdb:"))]))
            },
            layout
        )
            .map { withCustomPoster(it, CustomPosterScreens.DETAILS, layout) }
        // Only worth a row with another film besides this one.
        val current = "tmdb:$own"
        if (shown.none { it.id != current }) none
        else TitleCollectionSummary(collection.name, shown, shown.indexOfFirst { it.id == current })
    }

    /** TMDB's rating of titles whose pages were opened, by id, while the profile shows it. */
    private val tmdbRatings = HashMap<String, Double>()

    /** Continue Watching's TMDB art, by [cwArtKey]. */
    private val continueWatchingArt = HashMap<String, TmdbEnrichment.CardArt>()

    /**
     * Looks up TMDB's art and episode titles for Continue Watching when the profile has
     * `tmdb_enrich_continue_watching` on; [completion] gets whether anything new came, for
     * Home to show it ([continueWatching] reads it).
     */
    fun enrichContinueWatching(completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = tmdbSettings()
        if (!settings.enabled || !settings.enrichContinueWatching || !tmdbMetadata.isConfigured) return@run false
        val (main, upcoming) = continueWatchingRows()
        // At most CW_ENRICH_MAX lookups a time, of the cards that don't have their art yet.
        val wanted = (main + upcoming).filter { cwArtKey(it.contentId, it.videoId, settings) !in continueWatchingArt }.take(CW_ENRICH_MAX)
        if (wanted.isEmpty()) return@run false
        val semaphore = Semaphore(4)
        val found = coroutineScope {
            wanted.map { item ->
                async {
                    semaphore.withPermit {
                        val series = item.contentType != "movie"
                        val art = tmdbOrNull {
                            val tmdbId = tmdbIdFor(item.contentId, null, series) ?: return@tmdbOrNull null
                            val title = tmdbMetadata.title(tmdbId, series, settings.language)
                            val episode = if (series && item.season > 0 && settings.useEpisodes) {
                                tmdbMetadata.season(tmdbId, item.season, settings.language).firstOrNull { it.episode == item.episode }
                            } else null
                            TmdbEnrichment.continueWatching(title, episode, settings)
                        }
                        item to art
                    }
                }
            }.awaitAll()
        }
        var changed = false
        for ((item, art) in found) {
            if (art == null) continue
            continueWatchingArt[cwArtKey(item.contentId, item.videoId, settings)] = art
            changed = true
        }
        changed
    }

    /** By the switches the art depends on too, so changing one looks the card up again. */
    private fun cwArtKey(contentId: String, videoId: String, settings: TmdbSettings) =
        "$contentId|$videoId|${settings.language}|${settings.useArtwork}|${settings.useBasicInfo}|${settings.useEpisodes}"

    /** The Continue Watching art TMDB gave [entry], while the profile uses it. */
    private fun continueWatchingArtOf(entry: ProgressEntry, settings: TmdbSettings): TmdbEnrichment.CardArt? =
        if (settings.enabled && settings.enrichContinueWatching) continueWatchingArt[cwArtKey(entry.contentId, entry.videoId, settings)] else null

    /**
     * The addon whose catalog row or page last listed each title, by id: a title page asks it
     * first when the profile doesn't prefer the meta addons ([MetaAddonOrder]). Kept while the
     * app runs.
     */
    private val titleOrigins = HashMap<String, String>()

    private fun noteOrigin(addonId: String, titles: List<MetaSummary>) {
        titles.forEach { titleOrigins[it.id] = addonId }
    }

    /** [meta]'s title, kept for marks and sources; an error when no addon has it or the profile may not see it. */
    private suspend fun loadMeta(type: String, id: String): Meta {
        val meta = if (ServerItemRef.isServerId(id)) {
            (servers.details(currentSlot, id) ?: error("Its media server is no longer signed in, or doesn't have it any more"))
                .also { takeServerPlayedState(it) }
        } else {
            // The catalog's own addon first when the profile doesn't prefer the meta addons.
            val addonList = MetaAddonOrder.order(installed.values.toList(), { it.id }, titleOrigins[id], layout().preferExternalMetaAddon)
            addons.meta(addonList, type, id)
                // A title from a cast page is TMDB's: the addons know it by its IMDb id.
                ?: tmdbImdbId(type, id)?.let { addons.meta(addonList, type, it) }
                ?: error("No addon has details for this title")
        }
        // Opened by a cast page's `tmdb:` id: a parent's approval of that id counts too.
        val ref = TitleRef(meta.id, meta.rawType, meta.ageRating, meta.imdbId, aliases = listOf(id).filter { it != meta.id })
        if (parental.filter(listOf(ref), limits()) { it }.isEmpty()) error(NOT_ON_PROFILE)
        metas[meta.id] = meta
        return meta
    }

    /**
     * Sources for [videoId] (a movie's id, or an episode's): [onAnswer] gets each addon's
     * answer as it comes, then [onDone] runs once all have answered or timed out.
     */
    fun streams(type: String, videoId: String, onAnswer: (AddonStreams) -> Unit, onDone: () -> Unit): FetchRequest =
        FetchRequest(scope.launch {
            val slot = currentSlot
            val owner = bestMatchOwner(slot)
            val answers = askStreams(slot, type, videoId, onAnswer = onAnswer)
            // What Play best match would start, kept for Home's ready dot and Ready tonight.
            if (slot == currentSlot && !ServerItemRef.isServerId(videoId)) rememberBestMatch(slot, owner, type, videoId, rankSources(answers).best)
            onDone()
        })

    /**
     * Asks the addons (and, with [withServers], the profile's media servers) for [videoId]'s
     * sources, passing each answer on; all of them once done.
     */
    private suspend fun askStreams(
        slot: Int,
        type: String,
        videoId: String,
        withServers: Boolean = true,
        onAnswer: (AddonStreams) -> Unit
    ): List<AddonStreams> {
        val answers = mutableListOf<AddonStreams>()
        val answer: (AddonStreams) -> Unit = { answers += it; onAnswer(it) }
        val filters = badgeMatcher.filtersFor(badgeSettings().rules)
        // A title only on a media server plays from there alone.
        if (ServerItemRef.isServerId(videoId)) {
            answer(try {
                servers.streamsForItem(slot, videoId)?.let { (label, streams) -> AddonStreams(label, streams.map { it.toSummary(filters) }, null) }
                    ?: AddonStreams("Media server", emptyList(), "Its media server is no longer signed in")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AddonStreams("Media server", emptyList(), e.message ?: "Couldn't reach the server")
            })
            return answers
        }
        val askable = installed.values.filter { it.supportsResource("stream", type, videoId) }
        // The profile's own servers are asked at once with the addons; each answers as one.
        val meta = metas[videoId.substringBefore(':')] ?: metas.values.firstOrNull { m -> m.videos.any { it.id == videoId } }
        val year = meta?.releaseInfo?.take(4)?.toIntOrNull()
        coroutineScope {
            if (withServers) launch {
                servers.streams(slot, type, videoId, meta?.name, year) { account, streams, error ->
                    answer(AddonStreams(servers.label(account), streams.map { it.toSummary(filters) }, error))
                }
            }
            addons.streamsAsAnswered(askable, type, videoId, addonTimeouts.read().effectiveTimeoutMs).collect { result ->
                answer(AddonStreams(result.addon.displayName, result.streams.map { it.toSummary(filters, result.addon.id) }, result.error))
            }
        }
        return answers
    }

    // --- Ready tonight: the Best match kept per video ---

    /**
     * Whose picks [slot]'s file holds: the website profile's id while paired, else the device's
     * own profile. A profile the website puts in the same place starts with none of its picks.
     */
    private fun bestMatchOwner(slot: Int): String = account.knownProfileId(slot)?.let { "website:$it" } ?: "device"

    private fun bestMatchPicks(slot: Int): Map<String, BestMatchPick> =
        ReadyRules.decode(files.read(DeviceProfile.folderOf(slot) + BEST_MATCH_FILE), bestMatchOwner(slot))

    /**
     * Keeps [best] as [videoId]'s Best match (a playable source only), as the Android TV does
     * after a lookup; not when [slot] now holds another profile than [owner], who asked.
     */
    private fun rememberBestMatch(slot: Int, owner: String, type: String, videoId: String, best: StreamSummary?) {
        if (best?.url == null || bestMatchOwner(slot) != owner) return
        val pick = BestMatchPick(best.specLabels, CACHED_CHIP in best.chips, now())
        val merged = ReadyRules.merge(bestMatchPicks(slot), ReadyRules.key(type, videoId), pick) ?: return
        files.write(DeviceProfile.folderOf(slot) + BEST_MATCH_FILE, ReadyRules.encode(merged, owner))
    }

    /** How long Continue Watching must stay unchanged before Home's background ready check starts. */
    val readyCheckSettleMs: Long get() = ReadyRules.CHECK_SETTLE_MS

    /** How often Home reads readiness again, so a pick past its day loses its dot. */
    val readyRefreshMs: Long get() = ReadyRules.REFRESH_MS

    /** The key Home matches a card against [readyKeys] with. */
    fun bestMatchKey(type: String, videoId: String): String = ReadyRules.key(type, videoId)

    /** The videos whose Best match is a cached copy confirmed in the last day: they start at once. */
    fun readyKeys(): List<String> = ReadyRules.readyKeys(bestMatchPicks(currentSlot), now()).toList()

    // --- Best match preview: the title page names what Play would start ---

    /**
     * A source's spec line ([labels], then [cachedLabel] when [isCached]) in plain words, as the
     * Android TV shows it on a Simple profile: "4K · DV P8 · TrueHD Atmos · Cached" reads "Best
     * picture · Cinema sound · Starts now". The words are the app's, translated ([SpecLine.inPlainWords]).
     * Null when nothing is left to say.
     */
    fun plainSpecLine(
        labels: List<String>,
        isCached: Boolean,
        cachedLabel: String,
        bestPicture: String,
        hdPicture: String,
        sdPicture: String,
        cinemaSound: String,
        surroundSound: String,
        startsNow: String
    ): String? {
        val line = SpecLine.of(labels, isCached, cachedLabel) ?: return null
        val words = PlainSpecWords(bestPicture, hdPicture, sdPicture, cinemaSound, surroundSound, startsNow)
        return line.inPlainWords(words).text.takeIf { it.isNotBlank() }
    }

    /** The profile's "Show the pick on the Play button", synced from the website (on while unpaired). */
    val bestMatchPreviewEnabled: Boolean get() = playerExtrasSettings().bestMatchPreview

    /** How long the title page stays open before it asks the addons. */
    val bestMatchPreviewDwellMs: Long get() = ReadyRules.PREVIEW_DWELL_MS

    /** How long Play keeps focus before the title page asks. */
    val bestMatchPreviewPlayHoldMs: Long get() = ReadyRules.PREVIEW_PLAY_HOLD_MS

    /**
     * [videoId]'s Best match saved in the last day, shown at once without asking any addon; null
     * when there's none or the preview is off.
     */
    fun cachedBestMatchPreview(type: String, contentId: String, videoId: String): BestMatchPreviewSummary? {
        if (!bestMatchPreviewEnabled || ServerItemRef.isServerId(videoId)) return null
        decidedPreview(contentId, videoId)?.let { return it }
        val pick = bestMatchPicks(currentSlot)[ReadyRules.key(type, videoId)]?.takeIf { ReadyRules.isFresh(it, now()) } ?: return null
        return BestMatchPreviewSummary(videoId, pick.labels, pick.isCached, hasPick = true, isFinal = true)
    }

    /**
     * Asks the addons (and the profile's media servers) what Play would start for [videoId], as
     * the Android TV's `BestMatchPreviewer` does: [onUpdate] gets the best pick so far as each
     * answers, then a final one (with no pick when nothing can play); the pick is kept for Home's
     * ready dot. Asks nothing while the preview is off. [onDone] runs last either way.
     */
    fun previewBestMatch(
        type: String,
        contentId: String,
        videoId: String,
        onUpdate: (BestMatchPreviewSummary) -> Unit,
        onDone: () -> Unit
    ): FetchRequest = FetchRequest(scope.launch {
        if (!bestMatchPreviewEnabled) {
            onDone()
            return@launch
        }
        // Something other than the ranking picks the file: the note says what, and no addon is asked.
        decidedPreview(contentId, videoId)?.let {
            onUpdate(it)
            onDone()
            return@launch
        }
        val slot = currentSlot
        val owner = bestMatchOwner(slot)
        val sofar = mutableListOf<AddonStreams>()
        // The source count is the Android TV's: every source the addons gave, ruled out or not.
        fun summary(best: StreamSummary?, isFinal: Boolean, answers: List<AddonStreams>) = BestMatchPreviewSummary(
            videoId,
            best?.specLabels.orEmpty(),
            best?.chips?.contains(CACHED_CHIP) == true,
            hasPick = best != null,
            isFinal = isFinal,
            sourceCount = answers.sumOf { it.streams.size }
        )
        val answers = askStreams(slot, type, videoId) { answer ->
            sofar += answer
            rankSources(sofar).best?.takeIf { it.url != null }?.let { onUpdate(summary(it, isFinal = false, sofar.toList())) }
        }
        val best = rankSources(answers).best?.takeIf { it.url != null }
        if (slot == currentSlot && !ServerItemRef.isServerId(videoId)) rememberBestMatch(slot, owner, type, videoId, best)
        if (slot == currentSlot) onUpdate(summary(best, isFinal = true, answers))
        onDone()
    })

    /**
     * What Play on [videoId] (of [contentId]) starts when Best match's ranking doesn't choose it,
     * as the Android TV's `BestMatchPreviewer.decider` decides: the link saved for the video with
     * "Reuse last link", else the release group remembered for the show with "Reuse binge group"
     * and "Prefer the same group". A final preview with no labels and the note to show in their
     * place; null when the ranking chooses.
     */
    private fun decidedPreview(contentId: String, videoId: String): BestMatchPreviewSummary? {
        val settings = playerExtrasSettings()
        val note = when {
            reusableLink(videoId) != null -> BEST_MATCH_REUSED_LINK
            settings.preferBingeGroup && settings.reuseBingeGroup && linkMemory().bingeGroups[contentId] != null -> BEST_MATCH_BINGE_GROUP
            else -> return null
        }
        return BestMatchPreviewSummary(videoId, emptyList(), isCached = false, hasPick = true, isFinal = true, decidedBy = note)
    }

    /** When each "slot|profile|key" was last asked about in the background, found or not; kept while the app runs. */
    private val readyAttempts = HashMap<String, Long>()
    private val readyCheckLock = Mutex()

    /**
     * The Ready tonight row: the profile's watchlist movies (newest first) whose Best match is
     * ready, without those in [continueWatching], which carry the dot instead.
     */
    fun readyTonight(continueWatching: List<ProgressSummary>, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val ready = ReadyRules.readyKeys(bestMatchPicks(slot), now())
        val except = continueWatching.map { ReadyRules.key(it.contentType, it.videoId) }.toSet()
        ReadyRules.readyTonight(readyWatchlistMovies(), { ReadyRules.key("movie", it.id) }, ready, except)
    }

    /**
     * Asks the addons, one title at a time, about a few of [continueWatching] and then the
     * watchlist movies, so their Best match stays fresh (the Android TV's `HomeReadyChecker`).
     * Titles confirmed or asked about in the last twelve hours wait; at most six a call, each
     * given a minute. True when it asked about any. Only one check runs at a time.
     */
    fun checkReady(continueWatching: List<ProgressSummary>, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        // Off with either setting, as on the Android TV (HomeReadyChecker).
        if (!playerExtrasSettings().let { it.readyCheck && it.bestMatchPreview }) return@run false
        if (!readyCheckLock.tryLock()) return@run false
        try {
            val slot = currentSlot
            val owner = bestMatchOwner(slot)
            val prefix = "$slot|$owner|"
            val requests = continueWatching.map { ReadyRules.Request(ReadyRules.key(it.contentType, it.videoId), it.contentType, it.videoId) } +
                readyWatchlistMovies().map { ReadyRules.Request(ReadyRules.key("movie", it.id), "movie", it.id) }
            val attempts = readyAttempts.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
            val due = ReadyRules.candidates(requests.filterNot { ServerItemRef.isServerId(it.videoId) }, bestMatchPicks(slot), attempts, now())
            for (request in due) {
                if (slot != currentSlot || bestMatchOwner(slot) != owner) break
                // The addons only, as on the Android TV: the profile's media servers aren't asked
                // about titles in the background.
                val answers = withTimeoutOrNull(ReadyRules.LOOKUP_TIMEOUT_MS) {
                    askStreams(slot, request.type, request.videoId, withServers = false) {}
                }
                if (answers != null && slot == currentSlot) rememberBestMatch(slot, owner, request.type, request.videoId, rankSources(answers).best)
                // Counted once the lookup ends, found or not: leaving Home mid-lookup doesn't skip the title.
                readyAttempts[prefix + request.key] = now()
            }
            due.isNotEmpty()
        } finally {
            readyCheckLock.unlock()
        }
    }

    /**
     * Movies on the profile's watchlist, newest first, at most twenty: Trakt's while connected,
     * else MDBList's, else the Fetch website's watchlist. Shows are left out: which episode to
     * start isn't known until they're in Continue Watching.
     */
    private suspend fun readyWatchlistMovies(): List<MetaSummary> =
        watchlistTitles(moviesOnly = true, max = ReadyRules.WATCHLIST_MAX_MOVIES, quiet = true)

    /**
     * The profile's watchlist, newest first: Trakt's while connected, else MDBList's, else the
     * website's. [moviesOnly] leaves shows out. At most [max], within the profile's parental limits.
     * [quiet]: a source that can't be read counts as none (the next is tried); otherwise the
     * failure is thrown, so a caller can keep what it showed rather than an empty row.
     */
    private suspend fun watchlistTitles(moviesOnly: Boolean, max: Int, quiet: Boolean): List<MetaSummary> {
        val slot = currentSlot
        suspend fun <T : Any> read(block: suspend () -> T?): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (quiet) null else throw e
        }
        suspend fun <T> all(block: suspend () -> List<T>): List<T> = if (quiet) orNone(block) else block()
        fun typeOf(isMovie: Boolean) = if (isMovie) "movie" else "series"
        val titles: List<MetaSummary> = read { traktShelf.get(force = false) }?.let { shelf ->
            shelf.watchlist.filter { !moviesOnly || it.type == TrackedItem.TYPE_MOVIE }.sortedByDescending { it.addedAtEpochMs ?: 0L }
                .map { MetaSummary(it.imdbId, typeOf(it.type == TrackedItem.TYPE_MOVIE), it.title ?: "", it.poster ?: metahubPoster(it.imdbId), it.year?.toString()) }
        } ?: read { mdbListShelf.get(force = false) }?.let { shelf ->
            shelf.watchlist.filter { (!moviesOnly || it.type == "movie") && it.imdb != null }.sortedByDescending { it.listedAt }
                .map { MetaSummary(it.imdb!!, typeOf(it.type == "movie"), it.title ?: "", it.poster ?: metahubPoster(it.imdb!!), it.year?.toString()) }
        } ?: account.knownProfileId(slot)?.let { profileId ->
            // A profile with no PIN has no profile token: the device's own sign-in reads its lists.
            val token = read { account.profileToken(profileId) }
            val watchlist = all { account.client.lists(profileId, token) }.firstOrNull { it.kind == "watchlist" } ?: return@let null
            all { account.client.listItems(profileId, token, watchlist.id) }
                .filter { !moviesOnly || !TmdbCertifications.isSeries(it.type) }
                .sortedByDescending { it.addedAt?.let(::parseIsoInstantMillis) ?: 0L }
                .map {
                    MetaSummary(it.imdbId, typeOf(!TmdbCertifications.isSeries(it.type)), it.title ?: it.metadata?.name ?: "",
                        it.metadata?.poster ?: metahubPoster(it.imdbId), it.metadata?.year?.toString())
                }
        } ?: emptyList()
        return parental.filter(titles.filter { it.id.isNotBlank() }.take(max), limits()) { TitleRef(it.id, it.type) }
    }

    /**
     * A Simple profile's favourites row on Home: its watchlist, movies and shows, newest first
     * (the Android TV's Simple Home shows Continue Watching and the Watchlist, nothing else).
     * Fails when the watchlist can't be read, so Home keeps the row it showed rather than emptying it.
     */
    fun simpleWatchlist(completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        watchlistTitles(moviesOnly = false, max = SIMPLE_WATCHLIST_MAX, quiet = false)
    }

    /**
     * [answers] (what [streams] has passed on so far) in one list, best first by the profile's
     * Stream Selection rules, synced from the Fetch website (defaults while unpaired), and by
     * what this Apple TV plays. Call it again as each answer comes in.
     */
    fun rankSources(answers: List<AddonStreams>): RankedSources =
        rankSources(answers, rankingRules())

    /**
     * How each source answered a search for [videoId]'s sources so far ([answers]; [finished] once
     * all have answered or timed out): the addons asked, in order, then any media server that
     * answered. The Android TV's status chips on its player's Sources panel.
     */
    fun sourceStatuses(type: String, videoId: String, answers: List<AddonStreams>, finished: Boolean): List<SourceStatusSummary> {
        val expected = if (ServerItemRef.isServerId(videoId)) emptyList()
        else installed.values.filter { it.supportsResource("stream", type, videoId) }.map { it.displayName }
        val read = answers.map { answer ->
            SourceStatusRules.Answer(answer.addonName, answer.streams.size, answer.streams.count { it.url != null }, answer.error)
        }
        return SourceStatusRules.statuses(expected, read, finished).map { (name, status) ->
            SourceStatusSummary(name, status.label, isLoading = status == SourceStatus.LOADING, isNoted = status.isNoted)
        }
    }

    /** How the profile shows badges on the source list: synced from the website, the defaults while unpaired. */
    fun badgeDisplay(): BadgeDisplay = badgeSettings().toDisplay()

    /** The profile's badge packs, in the order they were added. */
    fun badgePacks(): List<BadgePackSummary> = badgeSettings().rules.toPackSummaries()

    /**
     * Reads the badge pack at [url] and makes it the one in use, where [setSyncedToggle] saves; one
     * already there is updated. Fails with the reason in English to translate. False when it wasn't saved.
     */
    fun addBadgePack(url: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val address = url.trim()
        require(address.isNotEmpty()) { BADGE_PACK_UNREADABLE }
        require(isWebAddress(address)) { "The address must start with http:// or https://." }
        fun full(rules: StreamBadgeRules) = rules.imports.size >= STREAM_BADGE_IMPORT_LIMIT && !rules.hasPack(address)
        require(!full(badgeSettings().rules)) { BADGE_PACKS_FULL }
        // The profile that asked, though another may be open once the pack has been read.
        val slot = currentSlot
        val import = readBadgePack(address)
        // Again on the settings as they are now: another device may have added one meanwhile.
        editBadgePacks(slot) { rules -> require(!full(rules)) { BADGE_PACKS_FULL }; rules.upsert(import) }
    }

    /** Reads the pack at [url] again, keeping the old badges when that fails. One removed meanwhile stays removed. */
    fun updateBadgePack(url: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        require(isWebAddress(url)) { BADGE_PACK_UNREADABLE }
        val slot = currentSlot
        val import = readBadgePack(url)
        editBadgePacks(slot) { rules ->
            val kept = rules.imports.firstOrNull { it.sourceUrl.equals(url, ignoreCase = true) }
            if (kept == null) rules else rules.upsert(import, activate = kept.isActive)
        }
    }

    /** Makes the pack at [url] the one the source list uses. */
    fun useBadgePack(url: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editBadgePacks { it.setActiveSource(url) }
    }

    /** Removes the pack at [url]; when it was the one in use, the first one left is used. */
    fun removeBadgePack(url: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editBadgePacks { it.removeSource(url) }
    }

    private fun StreamBadgeRules.hasPack(url: String) = imports.any { it.sourceUrl.equals(url, ignoreCase = true) }

    private suspend fun editBadgePacks(slot: Int = currentSlot, edit: (StreamBadgeRules) -> StreamBadgeRules): Boolean =
        editSynced(slot) { settings -> SyncedStreamBadges.with(settings, edit(SyncedStreamBadges.from(settings).rules)) }

    /** The pack at [url]; anything that goes wrong is one of the page's messages. */
    private suspend fun readBadgePack(url: String): StreamBadgeImport {
        val payload = try {
            withTimeoutOrNull(BADGE_IMPORT_TIMEOUT_MS) { readText(url, RegexGuard.MAX_BADGE_IMPORT_BYTES) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: error(BADGE_PACK_UNREADABLE)
        return withContext(guideDispatcher) {
            try {
                StreamBadgeRulesParser.parse(url, payload)
            } catch (e: IllegalArgumentException) {
                error(if (e.message.orEmpty().startsWith("This badge pack is too large")) BADGE_PACK_TOO_LARGE else BADGE_PACK_UNREADABLE)
            }
        }
    }

    /** The text at [url], given up on past [maxBytes] rather than held whole. */
    private suspend fun readText(url: String, maxBytes: Int): String {
        val transport = guideHttp
        if (transport !is ByteTransport) {
            val response = transport.execute(HttpRequest.get(url))
            check(response.isSuccessful && response.body.length <= maxBytes) { "HTTP ${response.code}" }
            return response.body
        }
        val pieces = ArrayList<ByteArray>()
        transport.stream(url, maxBytes.toLong()) { bytes, length -> pieces += bytes.copyOf(length) }
        val whole = ByteArray(pieces.sumOf { it.size })
        var at = 0
        pieces.forEach { piece ->
            piece.copyInto(whole, at)
            at += piece.size
        }
        return whole.decodeToString()
    }

    private fun badgeSettings(): StreamBadgeSettings = syncedJson()?.let { SyncedStreamBadges.from(it) } ?: StreamBadgeSettings()

    // --- Player extras: skip segments, Up Next, next-episode autoplay ---

    /** The profile's skip and Up Next settings: synced from the website, the Android TV's defaults while unpaired. */
    /** The player settings as the profile keeps them, for Settings › Playback. */
    private fun storedPlayerExtrasSettings(): PlayerExtrasSettings =
        syncedJson()?.let { SyncedPlayerExtras.from(it) } ?: PlayerExtrasSettings()

    /** What the player goes by: the profile's settings, with a Simple profile's preset over them. */
    private fun playerExtrasSettings(): PlayerExtrasSettings =
        storedPlayerExtrasSettings().let { if (isSimpleProfile) it.forSimpleProfile() else it }

    fun playerExtras(): PlayerExtrasSummary = playerExtrasSettings().let {
        PlayerExtrasSummary(autoPlayNextEpisode = it.autoPlayNextEpisode, countdownSeconds = it.countdownSeconds)
    }

    /**
     * Settings › Playback's switches: the profile's on the website, or while unpaired the ones
     * changed on this Apple TV (the Android TV's defaults until then).
     */
    fun playbackSettings(): PlaybackSettingsSummary = syncedJson()?.let { settings ->
        SyncedPlayerExtras.from(settings).toPlaybackSummary(SyncedPlayerExtras.thresholds(settings))
    } ?: PlayerExtrasSettings().toPlaybackSummary()

    /**
     * Saves Settings › Playback's switches in the profile's settings on the website, where the
     * Android TV and the phone hub edit them too; the rest of its player settings are kept. While
     * unpaired they are kept on this Apple TV, as the other synced settings are. True once saved.
     */
    fun savePlaybackSettings(summary: PlaybackSettingsSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { settings -> SyncedPlayerExtras.with(settings, SyncedPlayerExtras.from(settings).with(summary)) }
    }

    // --- What the player shows over the video, and its subtitle style (#1641) ---

    /** Each title's advisory, once read, for the rest of the session. */
    private val parentalGuides = mutableMapOf<String, List<ParentalWarning>>()

    /**
     * The player's display settings: the profile's synced ones (the Android TV's clock, pause
     * overlay, advisory, loading screen, skip silence, resolution cap and subtitle style), those
     * kept on this Apple TV while unpaired. [deviceSubtitleStyle] is the style an earlier build
     * kept here ([SubtitleStyleSummary.encoded]), used while unpaired until the style is changed.
     */
    fun playerDisplay(deviceSubtitleStyle: String?): PlayerDisplaySummary {
        val synced = syncedJson() ?: JsonObject(emptyMap())
        val settings = SyncedPlayerDisplay.from(synced)
        if (account.isPaired || SyncedPlayerDisplay.hasSubtitleStyle(synced)) return PlayerDisplaySummary.of(settings)
        return PlayerDisplaySummary.of(settings, SubtitleStyleSummary.decode(deviceSubtitleStyle)?.style ?: settings.subtitles)
    }

    /**
     * Saves the player's subtitle style (size, bold, outline, position, colours) in the profile's
     * settings: on the website, where the Android TV reads it, or on this Apple TV while it isn't
     * signed in. True once saved.
     */
    fun saveSubtitleStyle(style: SubtitleStyleSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { settings -> SyncedPlayerDisplay.withSubtitleStyle(settings, style.style) }
    }

    /**
     * The content advisory shown as a video starts, as on the Android TV: IMDb's parents guide for
     * [imdbId] ("Violence", "Moderate"), worst first, at most five. Empty for an id that isn't
     * IMDb's, or when the guide can't be reached.
     */
    fun parentalGuide(imdbId: String, completion: (List<ParentalLineSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val id = imdbId.substringBefore(':')
        val warnings = parentalGuides[id] ?: ParentalGuide.url(id)?.let { url ->
            val response = try {
                withTimeoutOrNull(ROW_TIMEOUT_MS) { guideHttp.execute(HttpRequest.get(url)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val read = response?.takeIf { it.isSuccessful }?.let { ParentalGuide.parse(it.body) }
            // An unreadable answer isn't kept, so the next playback asks again.
            read?.also { parentalGuides[id] = it }
        }.orEmpty()
        warnings.map(::ParentalLineSummary)
    }

    // --- The other synced settings (the Android TV's Layout, Details and TMDB pages) ---

    /**
     * A page of the profile's synced settings for Settings to edit ([SyncedSettingRows.HOME],
     * [SyncedSettingRows.DETAILS], [SyncedSettingRows.TMDB_PAGE]…): the website's, or those kept on
     * this Apple TV while unpaired (Tracking isn't offered then).
     */
    fun syncedSettings(page: String): List<SyncedSettingSectionSummary> {
        // Settings › Tracking's sources are the website's: unpaired, the Apple TV follows its defaults (watch-sync.md).
        if (!account.isPaired && page == SyncedSettingRows.TRACKING_PAGE) return emptyList()
        val settings = syncedJson() ?: JsonObject(emptyMap())
        val sections = if (SyncedExperience.isEssential(settings)) SyncedSettingRows.essentialPage(page) else SyncedSettingRows.page(page)
        val all = sections.flatMap { it.rows }
        // MDBList's ratings in the profile's order, as the title page shows them.
        val order = SyncedSettingRows.mdbListRatingOrder(settings)
        fun ordered(rows: List<SyncedSettingRow>): List<SyncedSettingRow> =
            if (page != SyncedSettingRows.MDBLIST_PAGE || rows.none { it.key.removePrefix("mdblist_show_") in order }) rows
            else rows.sortedBy { order.indexOf(it.key.removePrefix("mdblist_show_")) }
        return sections.map { section ->
            SyncedSettingSectionSummary(section.title, ordered(section.rows).map { row ->
                val available = SyncedSettingRows.available(settings, row, all)
                when (row) {
                    is SyncedSettingRow.Toggle -> SyncedSettingSummary(
                        row.feature, row.key, row.title, row.subtitle, isToggle = true,
                        on = SyncedSettingRows.isOn(settings, row), value = "", options = emptyList(), available = available
                    )
                    is SyncedSettingRow.Choice -> SyncedSettingSummary(
                        row.feature, row.key, row.title, row.subtitle, isToggle = false, on = false,
                        value = SyncedSettingRows.choice(settings, row),
                        options = SyncedSettingRows.options(settings, row).map { SettingOptionSummary(it.value, it.label) },
                        available = available, unit = row.unit?.name?.lowercase()
                    )
                }
            })
        }
    }

    /**
     * Whether the profile is in Essential mode, which shows fewer settings and changes none
     * (docs/essential-mode.md); synced, as the Android TV's Experience mode.
     */
    fun isEssential(): Boolean = SyncedExperience.isEssential(syncedJson())

    /** Switches between Essential ([essential]) and Advanced, where [setSyncedToggle] saves. */
    fun setEssential(essential: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { SyncedExperience.withMode(it, if (essential) ExperienceMode.ESSENTIAL else ExperienceMode.ADVANCED) }
    }

    /**
     * Turns one of [syncedSettings]' switches on or off: on the website while paired, else on this
     * Apple TV for the open profile, as the Android TV keeps its settings until it pairs.
     */
    fun setSyncedToggle(feature: String, key: String, on: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val row = SyncedSettingRows.find(feature, key) as? SyncedSettingRow.Toggle ?: error("Unknown setting")
        editSynced { SyncedSettingRows.withToggle(it, row, on) }
    }

    /** Picks one of [syncedSettings]' choices, where [setSyncedToggle] saves. */
    fun setSyncedChoice(feature: String, key: String, value: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val row = SyncedSettingRows.find(feature, key) as? SyncedSettingRow.Choice ?: error("Unknown setting")
        // Unpaired, Settings › Tracking isn't offered: the Apple TV follows its defaults then (watch-sync.md).
        if (!account.isPaired && feature == SyncedTrackingOptions.FEATURE) return@run false
        editSynced { SyncedSettingRows.withChoice(it, row, value) }
    }

    /** Moves [provider] up (-1) or down (+1) in MDBList's rating order (Settings › MDBList), where [setSyncedToggle] saves. */
    fun moveMdbListRating(provider: String, by: Int, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { SyncedSettingRows.withMdbListRatingMoved(it, provider, by) }
    }

    private suspend fun editSynced(slot: Int = currentSlot, edit: (JsonObject) -> JsonObject): Boolean =
        if (account.isPaired) account.editSettings(slot, edit) else deviceSettings.edit(slot, edit)

    // --- API keys (TMDB, MDBList, Anime Skip) ---

    /** The open profile's API key [name] ([ProviderKeyNames]); null when it has none. */
    fun providerKeyValue(name: String): String? = providerKey(name)?.takeIf { it.isNotBlank() }

    /**
     * Sets the open profile's API key [name] ([ProviderKeyNames]) to [value] (blank clears it): on
     * the website while paired, where the profile's other devices read it, else on this Apple TV.
     * False when the website couldn't save it.
     */
    fun setProviderKey(name: String, value: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        require(name in ProviderKeyNames.ALL) { "Unknown key" }
        if (account.isPaired) account.setProviderKey(currentSlot, name, value)
        else {
            deviceKeys.set(currentSlot, name, value)
            true
        }
    }

    /**
     * Looks up [videoId]'s skippable parts and gives the player its rules for them (the Skip
     * button, what the profile skips automatically, when Up Next shows). Needs the title's page
     * opened through [meta]; without it, or when nothing is found within [ROW_TIMEOUT_MS], the
     * session has no segments and Up Next goes by the threshold alone.
     */
    fun playbackExtras(contentId: String, videoId: String, completion: (PlaybackExtrasSession?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = playerExtrasSettings()
        val meta = metas[contentId]
        val video = meta?.videos?.firstOrNull { it.id == videoId }
        val isMovie = meta == null || meta.rawType == "movie" || video?.episode == null
        // Anime Skip's switch is read where Settings › Anime Skip saves it: the website's, or this Apple TV's while unpaired.
        val animeSkip = syncedJson()?.let { SyncedPlayerExtras.from(it).animeSkipEnabled } == true
        val clientId = if (animeSkip) providerKey(FetchProviderKeys.ANIME_SKIP) else null
        val segments = if (meta == null) emptyList() else withTimeoutOrNull(ROW_TIMEOUT_MS) {
            skipSources.segments(contentId, videoId, video?.season, video?.episode, isMovie, clientId, imdbId = meta.imdbId)
        }.orEmpty()
        val hasNext = nextVideo(contentId, videoId) != null
        PlaybackExtrasSession(PlaybackExtras(segments, settings, hasNext = hasNext, isMovie = isMovie), hasNext, isMovie)
    }

    // --- Skip markers (#1634): this Apple TV's IntroDB server and key, marking and reporting ---

    /** The IntroDB server markers are read from and sent to: the one set in [setIntroDbServer], else the public one. */
    private fun introDbServer(): String =
        deviceSecrets.read(INTRODB_SERVER_SECRET)?.let(SkipMarkerRules::normalizeServer) ?: IntroDbSegments.DEFAULT_URL

    private fun introDbApiKey(): String? = deviceSecrets.read(INTRODB_API_KEY_SECRET)?.trim()?.takeIf { it.isNotEmpty() }

    /** Settings › Playback's Skip markers: the IntroDB server set on this Apple TV and whether it has a key. */
    fun skipMarkerSettings(): SkipMarkerSettingsSummary = SkipMarkerSettingsSummary(
        server = deviceSecrets.read(INTRODB_SERVER_SECRET)?.let(SkipMarkerRules::normalizeServer).orEmpty(),
        hasApiKey = introDbApiKey() != null,
    )

    /** Whether [server] can be the IntroDB server: empty (the public one) or an http or https address. */
    fun isIntroDbServerValid(server: String): Boolean =
        server.isBlank() || SkipMarkerRules.normalizeServer(server) != null

    /**
     * Sets the IntroDB server for this Apple TV; empty goes back to the public one. False when
     * it isn't a valid address ([isIntroDbServerValid]; nothing changes) or the Keychain didn't
     * take it (read back to check).
     */
    fun setIntroDbServer(server: String): Boolean {
        val trimmed = server.trim()
        val normalized = if (trimmed.isEmpty()) null else SkipMarkerRules.normalizeServer(trimmed) ?: return false
        if (normalized != deviceSecrets.read(INTRODB_SERVER_SECRET)) {
            deviceSecrets.write(INTRODB_SERVER_SECRET, normalized)
            // Markers already read came from the old server.
            skipSources.forgetAll()
        }
        return deviceSecrets.read(INTRODB_SERVER_SECRET) == normalized
    }

    /**
     * Keeps this Apple TV's IntroDB API key in the Keychain; empty removes it. False when the
     * Keychain didn't take the change (read back to check).
     */
    fun setIntroDbApiKey(key: String): Boolean {
        val wanted = key.trim().takeIf { it.isNotEmpty() }
        deviceSecrets.write(INTRODB_API_KEY_SECRET, wanted)
        return introDbApiKey() == wanted
    }

    /**
     * Whether the player's Mark button shows for [videoId], as on the Android TV: only with an
     * IntroDB API key and an IMDb id for the title (and, for an episode, its season and number).
     * Needs the title's page opened through [meta]; null when it can't mark.
     */
    fun skipMarking(contentId: String, videoId: String): SkipMarkingSummary? {
        if (introDbApiKey() == null) return null
        return skipMarkerTarget(contentId, videoId)?.let { SkipMarkingSummary(it.isMovie) }
    }

    private fun skipMarkerTarget(contentId: String, videoId: String): SkipMarkerTarget? {
        val meta = metas[contentId] ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId }
        val isMovie = meta.rawType == "movie" || video?.episode == null
        return SkipMarkerRules.target(contentId, videoId, meta.imdbId, isMovie, video?.season, video?.episode)
    }

    /**
     * Sends the marker recorded with the Mark button, from [startSec] to [endSec], to IntroDB:
     * an episode's intro or a movie's end credits. True once IntroDB took it (the title's markers
     * are read again next time); false without a key or when IntroDB refused it.
     */
    fun submitSkipMarker(contentId: String, videoId: String, startSec: Double, endSec: Double, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val key = introDbApiKey() ?: return@run false
        val target = skipMarkerTarget(contentId, videoId) ?: return@run false
        skipSources.submitMarker(key, contentId, target, SkipMarkerRules.markedKind(target.isMovie), startSec, endSec)
    }

    /** Reports the Skip button's marker as wrong ([PlaybackMoment.buttonReportId]); true once AniSkip took it. */
    fun reportSkipMarker(reportId: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        reportId.isNotBlank() && skipSources.reportWrongAniSkip(reportId)
    }

    /**
     * The profile's subtitle choices for one playback, synced from the website (those kept on this
     * Apple TV while unpaired). [deviceLanguage]: this Apple TV's language, for "Same as the TV".
     */
    fun subtitleSession(deviceLanguage: String): SubtitleSession = SubtitleSession(
        SubtitlePreferences.from(syncedJson() ?: JsonObject(emptyMap()), deviceLanguage),
    )

    /**
     * The addons' subtitles for [videoId], the profile's languages first ([SubtitleSession]).
     * A slow or broken addon adds nothing; a title from a media server has none.
     */
    fun addonSubtitles(contentId: String, videoId: String, session: SubtitleSession, completion: (List<AddonSubtitleSummary>?, String?) -> Unit): FetchRequest =
        run(completion) {
            if (ServerItemRef.isServerId(videoId)) return@run emptyList()
            val type = metas[contentId]?.rawType ?: if (videoId.contains(':')) "series" else "movie"
            session.order(addons.subtitlesBySource(installed.values.toList(), type, videoId))
        }

    // --- Trailers ---

    private val trailers = YouTubeTrailers(http, now = now)
    /** This Apple TV's language and region for YouTube's feeds, as the app sets it ([setYouTubeLocale]). */
    private var youTubeLocale = com.fetch.tv.data.youtube.YouTubeLocale.DEFAULT
    private val youtube = YouTubeKit(http, secrets, files, scope, { currentSlot }, now) { youTubeLocale }

    /** The detail page shows its Trailer button (synced from the website; on while unpaired). */
    val showsTrailerButton: Boolean
        get() = syncedJson()?.let { SyncedTrailerButton.enabled(it) } ?: true

    // --- Layout: the profile's Home, row and title-page settings (#1640) ---

    /** The profile's synced layout settings; the Android TV's defaults while unpaired. */
    private fun layout(): SyncedLayoutSettings =
        syncedJson()?.let { SyncedLayoutSettings.of(it) } ?: SyncedLayoutSettings()

    /** How the profile lays Home and the title page out, for the screens to follow. */
    fun layoutSettings(): LayoutSummary = layout().toSummary()

    /**
     * Changes whenever the profile's layout settings do, the ones the kit applies included (row
     * names and order, hidden unreleased titles, custom posters): Home loads its rows again then.
     */
    fun layoutKey(): String = "${layout().rowsOnly().hashCode()}-${homeRowPins().hashCode()}"

    /** Changes whenever the profile's TMDB settings do: Home's hero is read again then. */
    fun tmdbKey(): String = tmdbSettings().hashCode().toString()

    /**
     * [titles] as [screen] ([CustomPosterScreens]) shows them: without those not out yet when
     * the profile hides unreleased titles, with its custom posters where it has them for that
     * screen, as the Android TV's catalog pipeline and `withCustomPosterUrls` do.
     */
    private fun shownTitles(titles: List<MetaPreview>, screen: String, layout: SyncedLayoutSettings = layout()): List<MetaSummary> {
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        val kept = if (layout.hideUnreleasedContent) titles.filterNot { it.isUnreleased(today) } else titles
        val pattern = layout.customPosterPatternFor(screen)
        return kept.map { it.toSummary(pattern) }
    }

    /** [titles] without those not out yet, when the profile hides them; for titles that are already summaries. */
    private fun releasedOnly(titles: List<MetaSummary>, layout: SyncedLayoutSettings = layout()): List<MetaSummary> {
        if (!layout.hideUnreleasedContent) return titles
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        return titles.filterNot { it.toReleaseProbe().isUnreleased(today) }
    }

    /** [title] with the profile's custom poster for [screen], when it has one. */
    private fun withCustomPoster(title: MetaSummary, screen: String, layout: SyncedLayoutSettings = layout()): MetaSummary {
        val pattern = layout.customPosterPatternFor(screen) ?: return title
        val custom = CustomPosters.of(pattern, title.id, title.id.takeIf { it.startsWith("tt") }, title.type) ?: return title
        return MetaSummary(
            title.id, title.type, title.name, custom.poster ?: title.poster, title.releaseInfo, title.background, title.logo,
            title.overview, title.genres, title.runtime, title.imdbRating, custom.landscape ?: title.landscapePoster, title.released,
            posterFallback = title.poster.takeIf { custom.poster != null },
        )
    }

    // --- Home's hero and Spotlight ---

    private val isKidsProfile: Boolean
        get() = account.profiles.firstOrNull { it.slot == currentSlot }?.isKidsProfile == true

    /**
     * The open profile is a Simple profile (kept on this Apple TV, as on the Android TV): Home
     * shows Continue Watching and the Watchlist only, Play starts the best match without the
     * sources list, and the player follows [PlayerExtrasSettings.forSimpleProfile]. A kids profile
     * keeps its own Home, so it is never Simple.
     */
    val isSimpleProfile: Boolean
        get() = !isKidsProfile && account.profiles.firstOrNull { it.slot == currentSlot }?.isSimple == true

    /** Turns Simple on or off for the profile in [slot], on this Apple TV only; false when it isn't there. */
    fun setSimple(slot: Int, simple: Boolean): Boolean = account.setSimple(slot, simple)

    /**
     * Home shows the hero above its rows: the focused title's backdrop, logo and details, as on
     * the Android TV (synced from the website; on while unpaired, off for a kids profile).
     */
    /** How long the Spotlight row rests on a card before it moves on, in milliseconds. */
    val spotlightAdvanceMs: Long get() = SpotlightRules.ADVANCE_MS

    val showsHomeHero: Boolean
        get() = !isKidsProfile && !isSimpleProfile && (syncedJson()?.let { SpotlightRules.heroEnabled(it) } ?: true)

    /** The hero's backdrop fills the screen behind the rows; off, only the hero's band (the synced `modern_hero_full_screen_backdrop`). */
    val heroFullScreenBackdrop: Boolean
        get() = syncedJson()?.let { SpotlightRules.fullScreenBackdrop(it) } ?: true

    /**
     * The Spotlight row's titles from Home's [rows] (in their order), as on the Android TV: for
     * when Continue Watching is empty, none for a kids profile, and none when fewer than
     * [SpotlightRules.MIN_ITEMS] titles qualify. Changes once a day.
     */
    fun spotlight(rows: List<CatalogRow>): List<MetaSummary> {
        if (isKidsProfile || isSimpleProfile) return emptyList()
        val day = Clock.System.todayIn(TimeZone.currentSystemDefault()).toEpochDays().toLong()
        val candidates = rows.map { row ->
            row.items.map { meta ->
                SpotlightRules.Candidate(meta, "${meta.type.lowercase()}:${meta.id}", meta.id.startsWith("__placeholder_"), meta.background != null, meta.logo != null)
            }
        }
        return SpotlightRules.pick(candidates, { isWatched(progress, it.id, it.type) }, day)
    }

    // --- Episode shuffle ---

    private val shuffleShows = ShuffleShows(files)
    private val episodeShuffle = EpisodeShuffle()

    /** Whether shows offer Shuffle: the profile's synced Layout setting, off while unpaired, as on the Android TV. */
    val shuffleAvailable: Boolean
        get() = account.isPaired && SyncedShuffle.available(account.settings(currentSlot).settings)

    private val shuffleProfile: String get() = loadedProfileId ?: "slot$currentSlot"

    /** Whether show [contentId] shuffles, and from which episodes; off while Shuffle isn't offered. */
    fun shuffleSettings(contentId: String): ShuffleSummary {
        val saved = shuffleShows.of(shuffleProfile)[contentId] ?: SavedShuffle()
        return ShuffleSummary(enabled = saved.enabled && shuffleAvailable, includeWatched = saved.includeWatched)
    }

    /** Turns shuffle on or off for show [contentId], from every episode ([includeWatched]) or the unwatched ones. */
    fun setShuffle(contentId: String, enabled: Boolean, includeWatched: Boolean) {
        if (contentId.isBlank()) return
        val removedAt = shuffleShows.of(shuffleProfile)[contentId]?.removedAt ?: 0L
        shuffleShows.save(shuffleProfile, contentId, SavedShuffle(enabled, includeWatched, removedAt))
        if (!enabled) episodeShuffle.clearSelection(currentSlot, contentId, ShuffleSurface.DETAIL)
    }

    /**
     * A shuffled episode of show [id], as the Android TV's: never the one picked before until
     * every other has been, and each visit's pick kept until [again] asks for another. From every
     * episode ([includeWatched]) or those not watched yet.
     */
    fun shufflePick(type: String, id: String, includeWatched: Boolean, again: Boolean, completion: (ShufflePick?, String?) -> Unit): FetchRequest =
        run(completion) {
            val meta = loadMeta(type, id)
            val watchedIds = progress.watched.toSet()
            val watched = meta.videos.filter { it.id in watchedIds && it.season != null && it.episode != null }
                .map { it.season!! to it.episode!! }.toSet()
            if (again) episodeShuffle.clearSelection(currentSlot, meta.id, ShuffleSurface.DETAIL)
            val picked = episodeShuffle.select(currentSlot, meta.id, meta.videos, includeWatched, watched, surface = ShuffleSurface.DETAIL)
            val counts = RandomEpisodePicker(meta.id, meta.videos, watched, emptyMap())
            ShufflePick(
                episode = picked?.let { video ->
                    EpisodeSummary(
                        id = video.id,
                        season = video.season ?: 0,
                        episode = video.episode ?: 0,
                        title = video.title.ifBlank { "Episode ${video.episode}" },
                        overview = video.overview,
                        thumbnail = video.thumbnail,
                        released = video.released?.take(10),
                        watched = video.id in watchedIds
                    )
                },
                unwatched = counts.count(false),
                all = counts.count(true)
            )
        }

    /**
     * Whether and how a title page plays its trailer by itself, as the profile's synced trailer
     * settings have it (Settings › Layout on the website or the Android TV): the TV's defaults
     * while unpaired.
     */
    val trailerAutoplay: TrailerAutoplaySummary
        get() {
            val synced = syncedJson()?.let { SyncedTrailerAutoplay.of(it) } ?: TrailerAutoplay()
            return TrailerAutoplaySummary(synced.enabled, synced.delaySeconds, synced.playInBackground, synced.pauseOnScroll)
        }

    /**
     * Home's hero trailer: the focused card's trailer behind the hero, muted unless turned up.
     * The profile's synced layout setting, off while unpaired, as the Android TV's default.
     */
    val heroTrailer: HeroTrailerSummary
        get() {
            val synced = syncedJson()?.let { SyncedHeroTrailer.of(it) } ?: HeroTrailer()
            // In the card only on landscape cards: the Apple TV's posters don't grow into a backdrop.
            return HeroTrailerSummary(
                enabled = synced.enabled && showsHomeHero,
                muted = synced.muted,
                inCard = synced.inCard && !isSimpleProfile && layout().landscapePosters,
            )
        }

    /** How long focus rests on a card before the hero's trailer starts. */
    val heroTrailerSettleMs: Long get() = HERO_TRAILER_SETTLE_MS

    /**
     * The trailers to try behind Home's hero, or in its focused card, for title [id], best
     * first; none while Home's trailer is off. Opens the title (as its page would) when it isn't
     * open yet.
     */
    fun heroTrailerIds(type: String, id: String, completion: (List<String>?, String?) -> Unit): FetchRequest = run(completion) {
        if (!heroTrailer.let { it.enabled || it.inCard }) return@run emptyList()
        val key = if (metas[id] != null) id else loadMeta(type, id).id
        trailerIdsOf(key)
    }

    /**
     * The trailers to try on the post-play screen for suggestion [id], best first: the Android
     * TV's post-play trailer, which plays by itself [postPlayTrailerDelayMs] after the video ends
     * when the profile's trailer autoplay (`trailer_enabled`) is on; none while it's off.
     */
    fun postPlayTrailerIds(type: String, id: String, completion: (List<String>?, String?) -> Unit): FetchRequest = run(completion) {
        if (!trailerAutoplay.enabled) return@run emptyList()
        val key = if (metas[id] != null) id else loadMeta(type, id).id
        trailerIdsOf(key)
    }

    /** The Android TV's countdown before the post-play trailer starts, in milliseconds. */
    val postPlayTrailerDelayMs: Long get() = POST_PLAY_TRAILER_DELAY_MS

    /**
     * Finds how to play the YouTube trailer [ytId] (from [MetaDetail.trailerIds]) in Apple's
     * player. [language] and [region] are this Apple TV's ("en", "US"): YouTube's answer, and
     * whether the trailer is blocked here, follow them. Never fails: a trailer that can't be
     * played comes back with its reason.
     */
    fun trailer(ytId: String, language: String, region: String, completion: (TrailerSummary?, String?) -> Unit): FetchRequest =
        run(completion) {
            when (val result = trailers.resolve(ytId, language.ifBlank { "en" }, region.ifBlank { "US" })) {
                is TrailerResult.Playable -> TrailerSummary(result.url, result.isHls, null)
                is TrailerResult.Failed -> TrailerSummary(null, false, result.reason.message)
            }
        }

    private val tmdbTrailers = TmdbTrailers(http, { providerKey(FetchProviderKeys.TMDB) })

    /** TMDB's trailers for a title, by [approvalTypeKey] of its id and the language asked in. */
    private val tmdbTrailerIds = HashMap<String, List<String>>()

    // --- YouTube ---

    /**
     * Whether the YouTube tab shows: the profile is signed in to YouTube and is neither a kids
     * profile nor one with an age limit, as the Android TV's sidebar.
     */
    fun youTubeTabShown(): Boolean = youTubeAllowed() && youtube.auth.load(currentSlot).signedIn

    /** Whether the profile may use regular YouTube at all (Settings › YouTube): not a kids profile or one with an age limit. */
    fun youTubeAllowed(): Boolean = limits().allowsLiveTv

    /** Whether the YouTube Kids tab shows: a kids profile whose parent turned YouTube Kids on in its rules. */
    fun youTubeKidsShown(): Boolean = limits().rules?.youTubeKids == true

    /** The language and region ("en", "US") YouTube's feeds and search come in. */
    fun setYouTubeLocale(language: String, region: String) {
        youTubeLocale = com.fetch.tv.data.youtube.YouTubeLocale(language.ifBlank { "en" }, region)
    }

    /** The open profile's YouTube sign-in and settings, for Settings › YouTube. */
    fun youTubeSettings(): YouTubeSettingsSummary = youtube.summary()

    /** Turns one of the profile's YouTube settings ([YouTubeSettingKeys]) on or off. */
    fun setYouTubeSetting(key: String, on: Boolean) = youtube.set(key, on)

    /** The tallest picture the profile's YouTube videos play in, one of [YouTubeVideoHeights]. */
    fun setYouTubeMaxVideoHeight(height: Int) = youtube.setMaxVideoHeight(height)

    /** Starts the device sign-in: a code to enter at youtube.com/activate (or the QR). */
    fun startYouTubeSignIn(completion: (YouTubeSignInCode?, String?) -> Unit): FetchRequest = run(completion) { youtube.startSignIn() }

    /** One poll of the pending sign-in; on approval it is saved to the profile that started it. */
    fun pollYouTubeSignIn(completion: (YouTubeSignInPoll?, String?) -> Unit): FetchRequest = run(completion) { youtube.pollSignIn() }

    fun cancelYouTubeSignIn() = youtube.cancelSignIn()

    /** Signs the profile out of YouTube here, and tells Google to drop the sign-in. */
    fun signOutOfYouTube() = youtube.signOut()

    /** The channels the signed-in account can act as. */
    fun youTubeChannels(completion: (List<YouTubeChannelSummary>?, String?) -> Unit): FetchRequest = run(completion) { youtube.channels() }

    /** Acts as [pageId]'s channel (null: the account's own) for feeds, history and search. */
    fun selectYouTubeChannel(pageId: String?, name: String) = youtube.selectChannel(pageId, name)

    /** A feed of the YouTube tab ([YouTubeFeeds]); [query] for Search. Left out per the profile's filter. */
    fun youTubeFeed(feed: String, query: String?, completion: (YouTubePageSummary?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.feed(feed, query) }

    /** The page after [token] of [feed]. */
    fun youTubeMore(feed: String, token: String, completion: (YouTubePageSummary?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.more(feed, token) }

    /** A channel's or playlist's page, or all of a row. */
    fun youTubeBrowse(browseId: String, params: String?, completion: (YouTubePageSummary?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.browse(browseId, params) }

    /** What YouTube's search box would suggest for [query]. */
    fun youTubeSuggestions(query: String, completion: (List<String>?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.client.searchSuggestions(query) }

    /** Home's "YouTube subscriptions" row, when the profile turned it on (Settings › YouTube). */
    fun youTubeHomeRow(completion: (List<YouTubeVideoSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        if (!youTubeAllowed()) emptyList() else youtube.homeRow()
    }

    fun youTubeKidsHome(completion: (YouTubeKidsSummary?, String?) -> Unit): FetchRequest = run(completion) {
        if (!youTubeKidsShown()) error("YouTube Kids is off for this profile")
        youtube.kidsHome()
    }

    fun youTubeKidsTab(params: String, completion: (List<YouTubeVideoSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        if (!youTubeKidsShown()) error("YouTube Kids is off for this profile")
        youtube.kidsTab(params)
    }

    /**
     * How to play YouTube video [videoId] in Apple's player: its stream (as trailers are found),
     * where to start, and SponsorBlock's segments. [watchedPercent] is the card's progress (-1:
     * none), [durationLabel] its length ("4:13"); [kids] for YouTube Kids, which never reports
     * history.
     */
    fun youTubePlay(
        videoId: String,
        watchedPercent: Int,
        durationLabel: String?,
        language: String,
        region: String,
        kids: Boolean,
        completion: (YouTubePlaybackSummary?, String?) -> Unit
    ): FetchRequest = run(completion) { youtube.play(videoId, watchedPercent, durationLabel, language, region, kids) }

    /** Where a YouTube video got to: the profile's resume point, and YouTube's watch history. */
    fun youTubeReport(videoId: String, positionMs: Long, durationMs: Long) = youtube.report(videoId, positionMs, durationMs)

    /**
     * What YouTube's player offers beside [videoId]: its caption tracks (translations into the
     * profile's subtitle languages, [deviceLanguage] standing in for "device"), the track to show
     * at once, the signed-in channel's rating and subscription, and what plays next (the next of
     * [playlistId], when the card played from one; [playlistIndex] -1 when unknown). Call after
     * [youTubePlay].
     */
    fun youTubeExtras(
        videoId: String,
        playlistId: String?,
        playlistIndex: Int,
        kids: Boolean,
        deviceLanguage: String,
        completion: (YouTubeExtrasSummary?, String?) -> Unit
    ): FetchRequest =
        run(completion) {
            val settings = syncedJson() ?: JsonObject(emptyMap())
            youtube.extras(
                videoId, kids, SubtitlePreferences.from(settings, deviceLanguage).targets, playlistId, playlistIndex.takeIf { it >= 0 }
            )
        }

    /** Subscribes to the channel of [videoId] ([youTubeExtras] asked about it first), or unsubscribes. */
    fun youTubeSubscribe(videoId: String, subscribed: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.subscribe(videoId, subscribed); true }

    /** The signed-in channel's playlists to save [videoId] to, each saying whether it holds it. */
    fun youTubePlaylists(videoId: String, completion: (List<YouTubePlaylistOptionSummary>?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.playlists(videoId) }

    /** Saves [videoId] to [playlistId], or takes it out. */
    fun youTubeSetInPlaylist(playlistId: String, videoId: String, inPlaylist: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.setInPlaylist(playlistId, videoId, inPlaylist); true }

    /** Makes a playlist holding [videoId]; [privacy] is one of [YouTubePrivacies]. */
    fun youTubeCreatePlaylist(title: String, videoId: String, privacy: String, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.createPlaylist(title, videoId, privacy); true }

    /** [videoId]'s like and dislike counts from Return YouTube Dislike: one, or none while they're off or unknown. */
    fun youTubeVotes(videoId: String, completion: (List<YouTubeVotesSummary>?, String?) -> Unit): FetchRequest =
        run(completion) { listOfNotNull(youtube.votes(videoId)) }

    /** The cues of caption track [trackId] of [videoId], remembered for the next video; null turns captions off. */
    fun youTubeCaptions(videoId: String, trackId: String?, completion: (List<YouTubeCaptionCueSummary>?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.captions(videoId, trackId) }

    /** Likes, dislikes or clears the rating of [videoId] ([status]: one of [YouTubeRatings]). */
    fun youTubeRate(videoId: String, status: String, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.rate(videoId, status); true }

    /** [videoId]'s description and first comments. */
    fun youTubeDetails(videoId: String, completion: (YouTubeDetailsSummary?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.details(videoId) }

    /** The comments after [token] (a [YouTubeDetailsSummary]'s or an earlier page's). */
    fun youTubeComments(token: String, completion: (YouTubeCommentsPageSummary?, String?) -> Unit): FetchRequest =
        run(completion) { youtube.comments(token) }

    /**
     * The YouTube trailers of [contentId] (a title [meta] opened) to try, best first, as the
     * Android TV picks them: TMDB's in the profile's TMDB language unless its synced TMDB settings
     * turn trailers off (and only with the profile's TMDB key from the website), then the addon's.
     * TMDB failing leaves the addon's.
     */
    fun trailerIds(contentId: String, completion: (List<String>?, String?) -> Unit): FetchRequest = run(completion) {
        trailerIdsOf(contentId)
    }

    private suspend fun trailerIdsOf(contentId: String): List<String> {
        val meta = metas[contentId] ?: return emptyList()
        val addon = meta.trailerYtIds.filter(YouTubeTrailers::isVideoId)
        val settings = syncedJson()?.let { SyncedTmdbTrailers.of(it) } ?: SyncedTmdbTrailers()
        if (!settings.enabled || !tmdbTrailers.isConfigured) return addon.distinct()
        val type = if (TmdbCertifications.isSeries(meta.rawType)) "series" else "movie"
        // Another profile opened meanwhile reads with its own key: its answer isn't this one's.
        val generation = profileGeneration
        val tmdb = try {
            val tmdbId = contentId.removePrefix("tmdb:").takeIf { contentId.startsWith("tmdb:") }?.toIntOrNull()
                ?: (meta.imdbId ?: contentId).substringBefore(':').takeIf { it.startsWith("tt") }?.let { imdb ->
                    val key = approvalTypeKey(type, imdb)
                    // Only ids TMDB found are kept: a miss here mustn't stop a cast page asking again for a parent's approval.
                    tmdbIdsOfImdb[key] ?: people.tmdbId(imdb, type)?.also { tmdbIdsOfImdb[key] = it }
                }
            if (tmdbId == null || generation != profileGeneration) {
                emptyList()
            } else {
                val key = approvalTypeKey(type, tmdbId.toString()) + "|" + settings.language
                tmdbTrailerIds[key] ?: tmdbTrailers.youTubeIds(tmdbId, type, settings.language)
                    .filter(YouTubeTrailers::isVideoId)
                    .also { if (generation == profileGeneration) tmdbTrailerIds[key] = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList() // Not kept: asked again next time.
        }
        return (tmdb + addon).distinct()
    }

    /**
     * The episode after [videoId] in season and episode order (specials aside), once it has aired;
     * null for a movie, the last episode, or a title whose page wasn't opened through [meta].
     * While the show shuffles, a shuffled episode instead, as the Android TV's
     * `EpisodeShufflePlayback`: never the one playing, and the same one each time it's asked
     * during an episode.
     */
    fun nextEpisode(contentId: String, videoId: String): EpisodeSummary? {
        val next = nextVideo(contentId, videoId) ?: return null
        return EpisodeSummary(
            id = next.id,
            season = next.season ?: 0,
            episode = next.episode ?: 0,
            title = next.title.ifBlank { "Episode ${next.episode}" },
            overview = next.overview,
            thumbnail = next.thumbnail,
            released = next.released?.take(10),
            watched = next.id in progress.watched
        )
    }

    private fun nextVideo(contentId: String, videoId: String): com.fetch.tv.domain.model.Video? {
        val meta = metas[contentId] ?: return null
        val current = meta.videos.firstOrNull { it.id == videoId } ?: return null
        val shuffle = shuffleSettings(meta.id)
        if (shuffle.enabled) {
            val episode = current.episode ?: return null
            val watchedIds = progress.watched.toSet()
            val watched = meta.videos.filter { it.id in watchedIds && it.season != null && it.episode != null }
                .map { it.season!! to it.episode!! }.toSet()
            return episodeShuffle.select(
                currentSlot, meta.id, meta.videos, shuffle.includeWatched, watched,
                surface = ShuffleSurface.PLAYBACK, current = (current.season ?: 0) to episode
            )
        }
        episodeShuffle.clearSelection(currentSlot, meta.id, ShuffleSurface.PLAYBACK)
        val next = WatchHistory.nextEpisode(meta.videos, current) ?: return null
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
        // Not out yet: nothing to go on to.
        return next.takeIf { it.released.isNullOrBlank() || it.released!!.take(10) <= today }
    }

    /**
     * What a source's long-press menu offers, as on the Android TV: prefer its addon, and never
     * play its release group, unless the profile's Stream Selection rules already say so. None
     * while unpaired: the rules are the website profile's.
     */
    fun sourceRules(source: StreamSummary): List<SourceRuleSummary> {
        val stream = source.stream ?: return emptyList()
        if (account.knownProfileId(currentSlot) == null) return emptyList()
        return sourceRulesFor(stream, SyncedRankingRules.from(account.settings(currentSlot).settings)).map { rule ->
            when (rule) {
                is SourceRule.PreferAddon -> SourceRuleSummary(SourceRuleSummary.PREFER_ADDON, rule.addon)
                is SourceRule.NeverReleaseGroup -> SourceRuleSummary(SourceRuleSummary.NEVER_GROUP, rule.group)
            }
        }
    }

    /**
     * Saves [rule] in the profile's Stream Selection rules on the website, where the phone hub
     * and the Android TV edit them too; rank the sources again once it's done.
     */
    fun addSourceRule(rule: SourceRuleSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val parsed = if (rule.kind == SourceRuleSummary.PREFER_ADDON) SourceRule.PreferAddon(rule.value) else SourceRule.NeverReleaseGroup(rule.value)
        account.editSettings(currentSlot) { settings -> SyncedRankingRules.with(settings, parsed.applyTo(SyncedRankingRules.from(settings))) }
    }

    // --- "Prefer this next time" ---

    /** What the player offers to prefer, once taken: [applyPreferenceSuggestion] saves one by its index. */
    private var offeredPreferences: List<PreferenceSuggestion> = emptyList()

    /**
     * Remembers [source], picked from the sources list over Best match's choice among [answers],
     * for the player's "Prefer this next time?", as the Android TV's sources screen does. Nothing
     * while unpaired: the rules it would change are the website profile's.
     */
    fun recordManualPick(source: StreamSummary, answers: List<AddonStreams>) {
        val picked = source.stream ?: return
        if (account.knownProfileId(currentSlot) == null) return
        val streams = answers.flatMap { it.streams }.mapNotNull { it.stream }
        PreferNextTime.recordManualPick(picked, streams, rankingRules(), AppleTv4K, now())
    }

    /**
     * What to offer a few seconds into playback, once: empty when nothing was picked over Best
     * match, or when it was picked more than three minutes ago (the Android TV's limit).
     */
    fun takePreferenceSuggestions(): List<PreferenceSuggestionSummary> {
        val pending = PreferNextTime.take(PREFER_NEXT_TIME_MAX_AGE_MS, now())
        offeredPreferences = pending?.suggestions.orEmpty()
        return offeredPreferences.map(::preferenceSummary)
    }

    /** Saves the offered suggestion at [index] in the profile's Stream Selection rules on the website. */
    fun applyPreferenceSuggestion(index: Int, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val suggestion = offeredPreferences.getOrNull(index)
        suggestion != null && account.editSettings(currentSlot) { settings ->
            SyncedRankingRules.with(settings, suggestion.applyTo(SyncedRankingRules.from(settings)))
        }
    }

    // --- Auto-play's source rules: reused links, binge groups, the next source after a failure ---

    private val autoPlaySelection = StreamAutoPlaySelection(isPlayable = { it.playableUrl() != null })
    private val nextSources = NextSourceRules(autoPlaySelection)

    /** The profile's Stream Selection rules: synced from the website, those kept on this Apple TV while unpaired. */
    private fun rankingRules(): StreamRankingRules = syncedJson()?.let { SyncedRankingRules.from(it) } ?: StreamRankingRules()

    /** The Best match rules for Settings › Playback › Stream ranking, as they are now. */
    fun rankingRuleSections(): List<RankingSectionSummary> =
        RankingRuleRows.sections(rankingRules()).map { section -> RankingSectionSummary(section.title, section.rows.map(::RankingRuleSummary)) }

    /** What the rules contradict each other on, in English to translate. */
    fun rankingConflicts(): List<String> = RankingRuleRows.conflicts(rankingRules())

    /** Sets the rule [id] to [values] ([RankingRuleSummary.values]; "true"/"false" for a switch), where [setSyncedToggle] saves. */
    fun setRankingRule(id: String, values: List<String>, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { settings -> SyncedRankingRules.with(settings, RankingRuleRows.with(SyncedRankingRules.from(settings), id, values)) }
    }

    /** [answers]' sources ranked as the shared rules want them, with the summary each came from. */
    private class RankedStreams(val ranked: List<RankedStream>, private val summaries: List<StreamSummary>) {
        fun summaryOf(stream: Stream): StreamSummary? = summaries.firstOrNull { it.stream === stream }
    }

    private fun rankStreams(answers: List<AddonStreams>, rules: StreamRankingRules): RankedStreams {
        val summaries = answers.flatMap { it.streams }.filter { it.stream != null }
        val ranked = StreamRanker.rank(summaries.map { it.stream!! }, rules, AppleTv4K, isPlayable = { it.playableUrl() != null })
        return RankedStreams(ranked, summaries)
    }

    /** (season, episode) of [videoId] in [contentId]'s episodes; null for a movie or an unknown episode. */
    private fun episodeOf(contentId: String, videoId: String): Pair<Int?, Int>? {
        val video = metas[contentId]?.videos?.firstOrNull { it.id == videoId } ?: return null
        return video.season to (video.episode ?: return null)
    }

    private fun linkMemoryPath(slot: Int): String = DeviceProfile.folderOf(slot) + LINK_MEMORY_FILE

    /** [slot]'s reused links and binge groups, as the Android TV's `StreamLinkCacheDataStore` keeps them. */
    private fun linkMemory(slot: Int = currentSlot): StreamLinkMemory =
        StreamLinkMemory.decode(files.read(linkMemoryPath(slot)), bestMatchOwner(slot))

    private fun saveLinkMemory(slot: Int, change: (StreamLinkMemory) -> StreamLinkMemory) {
        val before = linkMemory(slot)
        val after = change(before)
        if (after != before) files.write(linkMemoryPath(slot), after.encode())
    }

    /**
     * The link that last played [videoId], when the profile's "Reuse last link" is on and it played
     * within its cache hours: offered on the sources list before any addon answers. Not for a
     * media server's titles, nor when the addon that gave it (by id: another addon with the same
     * name doesn't count) is no longer on the profile.
     */
    fun reusableLink(videoId: String): ReusableLinkSummary? {
        val settings = playerExtrasSettings()
        if (!settings.reuseLastLink || ServerItemRef.isServerId(videoId)) return null
        val link = linkMemory().validLink(videoId, settings.reuseLastLinkCacheHours, now()) ?: return null
        val addonId = link.addonId ?: return null
        if (!installed.containsKey(addonId)) return null
        val filters = badgeMatcher.filtersFor(badgeSettings().rules)
        return ReusableLinkSummary(link.toStream().toSummary(filters, addonId), link.savedAtMs)
    }

    /**
     * [source] started playing [videoId] (of [contentId]): kept as the link to reuse, and its
     * binge group as the show's, as the Android TV keeps them. [reusedSavedAtMs] is
     * [ReusableLinkSummary.savedAtMs] when it was the reused link (it keeps its age), else 0.
     */
    fun sourceStarted(contentId: String, videoId: String, source: StreamSummary, reusedSavedAtMs: Long) {
        val stream = source.stream ?: return
        if (ServerItemRef.isServerId(videoId)) return
        saveLinkMemory(currentSlot) { memory ->
            val withLink = memory.withLink(videoId, stream, now(), reusedSavedAtMs.takeIf { it > 0 }, source.addonId)
            if (videoId != contentId) withLink.withBingeGroup(contentId, stream) else withLink
        }
    }

    /** [url] didn't open for [videoId]: it isn't offered again as the link to reuse. */
    fun sourceFailed(videoId: String, url: String) {
        saveLinkMemory(currentSlot) { it.withoutLink(videoId, url) }
    }

    /**
     * What Play best match on [videoId]'s sources list starts, out of [answers] so far: with
     * "Reuse binge group" (and "Prefer the same group"), a source in the group the show last
     * played from; else the best match. Null while nothing can play.
     */
    fun bestMatchPick(answers: List<AddonStreams>, contentId: String, videoId: String): PlayPickSummary? {
        val rules = rankingRules()
        if (videoId != contentId) {
            val streams = rankStreams(answers, rules)
            val remembered = linkMemory().bingeGroups[contentId]
            nextSources.rememberedGroup(streams.ranked, remembered, episodeOf(contentId, videoId), playerExtrasSettings())
                ?.let(streams::summaryOf)
                ?.let { return PlayPickSummary(it, "Same release as last episode") }
        }
        return rankSources(answers, rules).best?.takeIf { it.url != null }?.let { PlayPickSummary(it, null) }
    }

    /**
     * The next episode's source out of its [answers] so far, by the profile's auto-play rules
     * (shared [NextSourceRules]): the group [previous] played from (or, with "Reuse binge group",
     * the one remembered for the show) as soon as it shows up, unless "Prefer the same group" is
     * off; with "Fall back" off, nothing without it; the next file of the same release; with
     * "Start early", a best match good enough to start without waiting; else, once [finished],
     * the best match. [fromVideoId] played; [toVideoId] is wanted.
     */
    fun nextEpisodePick(
        answers: List<AddonStreams>,
        previous: StreamSummary?,
        contentId: String,
        fromVideoId: String,
        toVideoId: String,
        finished: Boolean,
    ): NextEpisodePickSummary {
        val settings = playerExtrasSettings()
        val rules = rankingRules()
        val streams = rankStreams(answers, rules)
        val playing = previous?.stream
        val group = playing?.let(RememberedBingeGroup::of)
            ?: linkMemory().bingeGroups[contentId]?.takeIf { settings.reuseBingeGroup }
        val decision = nextSources.nextEpisode(
            ranked = streams.ranked,
            group = group,
            playingFilename = playing?.behaviorHints?.filename,
            current = episodeOf(contentId, fromVideoId),
            next = episodeOf(contentId, toVideoId),
            settings = settings,
            rankingRules = rules,
            finished = finished,
        )
        return when (decision) {
            is NextSourceRules.Decision.Play -> {
                val note = when (decision.decidedBy) {
                    NextSourceRules.DecidedBy.SAME_GROUP, NextSourceRules.DecidedBy.SAME_RELEASE -> "Same release as last episode"
                    NextSourceRules.DecidedBy.BEST_MATCH -> null
                }
                NextEpisodePickSummary(streams.summaryOf(decision.stream), note, waiting = false, onlySameGroup = false)
            }
            NextSourceRules.Decision.Wait -> NextEpisodePickSummary(null, null, waiting = true, onlySameGroup = false)
            is NextSourceRules.Decision.Nothing -> NextEpisodePickSummary(null, null, waiting = false, onlySameGroup = decision.onlySameGroup)
        }
    }

    /**
     * How long a Simple profile's Play waits for slower addons before it starts the best match
     * so far: the profile's auto-play timeout (`stream_auto_play_timeout_seconds`).
     */
    val sourceTimeoutMs: Long get() = playerExtrasSettings().sourceTimeoutSeconds * 1000L

    /** The profile's "Try the next stream when one fails" (on while unpaired, as on the Android TV). */
    val nextSourceOnFailure: Boolean get() = playerExtrasSettings().nextSourceOnFailure

    // --- Play's own pick: "Auto stream selection" (the Android TV's direct auto-play) ---

    private val directAutoPlay = DirectAutoPlay(autoPlaySelection)

    private fun storedAutoPlaySettings(): StreamAutoPlaySettings =
        syncedJson()?.let { SyncedStreamAutoPlay.from(it) } ?: StreamAutoPlaySettings()

    /** Settings › Playback's "Auto stream selection": the profile's on the website, or this Apple TV's while unpaired. */
    fun autoPlaySettings(): AutoPlaySettingsSummary = AutoPlaySettingsSummary.of(storedAutoPlaySettings())

    /**
     * Saves "Auto stream selection" in the profile's settings on the website, where the Android TV
     * and the phone hub edit it too; while unpaired, on this Apple TV. True once saved. A Regex
     * match pattern that can't run isn't saved (check it with [isUsableAutoPlayRegex] first).
     */
    fun saveAutoPlaySettings(summary: AutoPlaySettingsSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        if (summary.regex.isNotBlank() && !summary.regexUsable) return@run false
        editSynced { settings -> SyncedStreamAutoPlay.with(settings, summary.toSettings()) }
    }

    /** Whether [pattern] is one Regex match can run (linear-time RE2, as on the other apps). */
    fun isUsableAutoPlayRegex(pattern: String): Boolean = AutoPlayPattern.compile(pattern) != null

    /** The Android TV's ready-made Regex match patterns. */
    fun autoPlayRegexPresets(): List<RegexPresetSummary> = AutoPlaySettingsSummary.regexPresets

    /** The installed addons that give sources, by name, for "Allowed addons". */
    fun streamAddonNames(): List<String> =
        installed.values.filter { addon -> addon.resources.any { it.name == "stream" } }.map { it.displayName }.distinct()

    /**
     * Whether Play on [videoId] (of [contentId]) picks a source by itself rather than showing the
     * list: "Auto stream selection" isn't Manual (a Regex match pattern that runs), or, with
     * "Reuse binge group", the show has a remembered release. A Simple profile has its own Play.
     */
    fun autoPlayActive(contentId: String, videoId: String): Boolean {
        if (isSimpleProfile) return false
        return directAutoPlay.isActive(storedAutoPlaySettings(), rememberedGroup(contentId, videoId) != null)
    }

    /** How long Play waits for slower addons before it picks, in ms; 0 for Instant or Unlimited. */
    val autoPlayWaitMs: Long get() = storedAutoPlaySettings().timeoutSeconds.let {
        if (StreamAutoPlaySettings.isBounded(it)) it * 1000L else 0L
    }

    /** However long the wait, the list shows after this long without a pick. */
    val autoPlayHardTimeoutMs: Long get() = DirectAutoPlay.HARD_TIMEOUT_MS

    private fun rememberedGroup(contentId: String, videoId: String): RememberedBingeGroup? {
        if (videoId == contentId) return null
        val settings = playerExtrasSettings()
        if (!settings.reuseBingeGroup || !settings.preferBingeGroup) return null
        return linkMemory().bingeGroups[contentId]
    }

    /**
     * What Play on [videoId] does with [answers] so far ([finished] once every addon has answered),
     * [elapsedMs] after it was pressed, by the profile's "Auto stream selection" as the Android TV
     * decides it (shared [DirectAutoPlay]): play a source, keep waiting, or show the list.
     */
    fun autoPlayDecision(
        type: String,
        answers: List<AddonStreams>,
        contentId: String,
        videoId: String,
        finished: Boolean,
        elapsedMs: Long,
    ): AutoPlayDecisionSummary {
        val settings = storedAutoPlaySettings()
        val rules = rankingRules()
        // In the installed addons' order, as the Android TV lists them; media servers (not addons) first.
        val order = installed.values.map { it.displayName }
        val ordered = answers.sortedBy { answer -> order.indexOf(answer.addonName).let { if (it < 0) -1 else it } }
        val summaries = ordered.flatMap { it.streams }.filter { it.stream != null }
        val streams = summaries.map { it.stream!! }
        val remembered = rememberedGroup(contentId, videoId)?.let { group ->
            nextSources.rememberedGroup(
                StreamRanker.rank(streams, rules, AppleTv4K, isPlayable = { it.playableUrl() != null }),
                group, episodeOf(contentId, videoId), playerExtrasSettings(),
            )
        }
        val streamAddons = if (ServerItemRef.isServerId(videoId)) emptyList()
        else installed.values.filter { it.supportsResource("stream", type, videoId) }.map { it.displayName }
        val decision = directAutoPlay.decide(
            streams = streams,
            settings = settings,
            installedAddonNames = order.toSet(),
            rememberedGroupMatch = remembered,
            answeredNames = answers.mapTo(HashSet()) { it.addonName },
            neededNames = autoPlaySelection.sourcesNeededForPick(settings.selectedAddons, streamAddons, emptyList()),
            allAnswered = finished,
            elapsedMs = elapsedMs,
            rankingRules = rules,
            device = AppleTv4K,
        )
        return when (decision) {
            is DirectAutoPlay.Decision.Play -> AutoPlayDecisionSummary(
                summaries.firstOrNull { it.stream === decision.stream },
                "Same release as last episode".takeIf { decision.sameGroup },
                waiting = false,
            )
            DirectAutoPlay.Decision.Wait -> AutoPlayDecisionSummary(null, null, waiting = true)
            DirectAutoPlay.Decision.ShowList -> AutoPlayDecisionSummary(null, null, waiting = false)
        }
    }

    // --- Video quality for an HLS stream in Apple's player ---

    /** The heights an HLS master [playlist] offers, highest first; empty when there's nothing to choose. */
    fun hlsQualityOptions(playlist: String): List<Int> = HlsQuality.options(playlist)

    /** The tallest picture Apple's player may pick for [choice] (0 is Auto) under [capHeight]; 0 is no limit. */
    fun hlsMaxHeight(choice: Int, capHeight: Int): Int = HlsQuality.maxHeight(choice, capHeight)

    // --- The player's controls and audio language, synced; Night mode, kept on this Apple TV ---

    /** How the player's controls behave and which audio it asks for: the profile's synced settings, or this Apple TV's while unpaired. */
    fun playerControls(): PlayerControlsSummary = PlayerControlsSummary.of(
        syncedJson()?.let { SyncedPlayerControls.from(it) } ?: PlayerControlSettings()
    )

    /** Saves [summary] in the profile's settings on the website, or on this Apple TV while unpaired. True once saved. */
    fun savePlayerControls(summary: PlayerControlsSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editSynced { settings -> SyncedPlayerControls.with(settings, summary.toSettings()) }
    }

    // --- The tracks you chose for a title, kept on this Apple TV (the Android TV's track memory) ---

    private fun trackMemoryPath(slot: Int = currentSlot) = DeviceProfile.folderOf(slot) + TRACK_MEMORY_FILE

    private fun trackMemory(): RememberedTrackStore = RememberedTrackStore.decode(files.read(trackMemoryPath()))

    private fun editTrackMemory(contentId: String, change: (RememberedTracks) -> RememberedTracks) {
        files.write(trackMemoryPath(), trackMemory().with(contentId, change).encode())
    }

    /** The audio track chosen in the player for [contentId] (a show's episodes share it): its language and name. */
    fun rememberAudioTrack(contentId: String, language: String, name: String) = editTrackMemory(contentId) {
        it.copy(audioLanguage = language.ifBlank { null }, audioName = name.ifBlank { null })
    }

    /** Subtitles turned off in the player for [contentId]. */
    fun rememberSubtitlesOff(contentId: String) = editTrackMemory(contentId) {
        it.copy(subtitle = RememberedTracks.SUBTITLE_OFF, subtitleLanguage = null, subtitleName = null, subtitleForced = false, subtitleUrl = null)
    }

    /** One of the file's subtitle tracks chosen in the player for [contentId]. */
    fun rememberFileSubtitle(contentId: String, language: String, name: String, forced: Boolean) = editTrackMemory(contentId) {
        it.copy(subtitle = RememberedTracks.SUBTITLE_FILE, subtitleLanguage = language.ifBlank { null }, subtitleName = name.ifBlank { null }, subtitleForced = forced, subtitleUrl = null)
    }

    /** An addon's subtitle chosen in the player for [contentId]. */
    fun rememberAddonSubtitle(contentId: String, language: String, url: String) = editTrackMemory(contentId) {
        it.copy(subtitle = RememberedTracks.SUBTITLE_ADDON, subtitleLanguage = language.ifBlank { null }, subtitleName = null, subtitleForced = false, subtitleUrl = url)
    }

    /**
     * The audio track chosen before for [contentId], found again among the file's (their
     * [languages], [names] and [codecs] in the player's order, "" for none): its index, or -1.
     */
    fun rememberedAudioIndex(contentId: String, languages: List<String>, names: List<String>, codecs: List<String>): Int =
        RememberedTrackPick.audio(trackMemory()[contentId], candidates(languages, names, codecs, emptyList())) ?: -1

    /** What was chosen for subtitles for [contentId]: "off", "file", "addon", or "" for nothing. */
    fun rememberedSubtitleKind(contentId: String): String = trackMemory()[contentId]?.subtitle.orEmpty()

    /** The file subtitle chosen before for [contentId], found again among the file's; its index, or -1. */
    fun rememberedFileSubtitleIndex(contentId: String, languages: List<String>, names: List<String>, forced: List<Boolean>): Int =
        RememberedTrackPick.subtitle(trackMemory()[contentId], candidates(languages, names, emptyList(), forced)) ?: -1

    /**
     * The addon subtitle chosen before for [contentId], among the addons' ([urls] and their
     * [languages]): the same link, else the first in the same language; its index, or -1.
     */
    fun rememberedAddonSubtitleIndex(contentId: String, urls: List<String>, languages: List<String>): Int {
        val remembered = trackMemory()[contentId]?.takeIf { it.subtitle == RememberedTracks.SUBTITLE_ADDON } ?: return -1
        urls.indexOf(remembered.subtitleUrl).takeIf { it >= 0 }?.let { return it }
        return languages.indexOfFirst { SubtitleLanguages.matches(it, remembered.subtitleLanguage) }
    }

    private fun candidates(languages: List<String>, names: List<String>, codecs: List<String>, forced: List<Boolean>) =
        languages.indices.map { i ->
            TrackCandidate(
                language = languages[i].ifBlank { null },
                name = names.getOrNull(i)?.ifBlank { null },
                codec = codecs.getOrNull(i)?.ifBlank { null },
                forced = forced.getOrNull(i) ?: false,
            )
        }

    /**
     * Which of the file's audio tracks to start on, by their [trackLanguages] in the player's
     * order ("" when a track names none): its index, or -1 to keep the file's default track.
     * [languages] are the profile's, best first ([PlayerControlsSummary.audioLanguages]).
     */
    fun audioTrackIndex(languages: List<String>, trackLanguages: List<String>): Int =
        AudioLanguagePreference.pickTrack(languages, trackLanguages.mapIndexed { index, language -> index to language.ifBlank { null } }) ?: -1

    /**
     * The title's original language from TMDB ("ja"), for "Original language" audio, as the
     * Android TV takes it from TMDB enrichment; "" when TMDB is off or doesn't say.
     */
    fun originalLanguage(type: String, contentId: String, completion: (String?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = tmdbSettings()
        if (!settings.enabled || !tmdbMetadata.isConfigured || ServerItemRef.isServerId(contentId)) return@run ""
        val series = TmdbCertifications.isSeries(type)
        tmdbOrNull { tmdbIdFor(contentId, null, series)?.let { tmdbMetadata.title(it, series, settings.language) } }
            ?.language.orEmpty()
    }

    /**
     * Night mode and the volume boost on mpv: the commands that put the Android TV's compressor
     * ([nightMode]) and its limited boost of [boostDb] in mpv's audio filters, or take them out
     * when neither is on ([MpvAudioDynamicsFilter]), each as one mpv command's words.
     */
    fun audioDynamicsCommands(nightMode: Boolean, boostDb: Int): List<List<String>> =
        MpvAudioDynamicsFilter.commands(amplificationDb = boostDb, nightMode = nightMode).map { it.toList() }

    /**
     * The source to try after [failedUrls] wouldn't open, out of [answers]: the next one Best
     * match would take (shared [StreamAutoPlaySelection.nextAfterFailure]); null when none is left.
     */
    fun sourceAfterFailure(answers: List<AddonStreams>, failedUrls: List<String>): StreamSummary? {
        val rules = rankingRules()
        val summaries = answers.flatMap { it.streams }.filter { it.stream != null }
        val failed = failedUrls.toSet()
        val next = autoPlaySelection.nextAfterFailure(
            streams = summaries.map { it.stream!! },
            mode = StreamAutoPlayMode.BEST_MATCH,
            installedAddonNames = installed.values.mapTo(HashSet()) { it.displayName },
            selectedAddons = emptySet(),
            failed = { it.playableUrl() in failed },
            rankingRules = rules,
            device = AppleTv4K,
        ) ?: return null
        return summaries.firstOrNull { it.stream === next }
    }

    /**
     * The source to play the next channel from, out of its [answers]: one from the same release
     * as [previous] (its addon's binge group) when there is one, else Play best match's.
     */
    fun nextEpisodeSource(answers: List<AddonStreams>, previous: StreamSummary?): StreamSummary? {
        val ranked = rankSources(answers)
        val group = previous?.stream?.behaviorHints?.bingeGroup?.trim()?.takeIf { it.isNotEmpty() }
        val sameRelease = group?.let { g ->
            ranked.sources.firstOrNull { it.source.url != null && it.source.stream?.behaviorHints?.bingeGroup == g }?.source
        }
        return sameRelease ?: ranked.best
    }

    // --- Cast pages ---

    private val people = TmdbPeople(http, { providerKey(FetchProviderKeys.TMDB) })

    /**
     * The cast page of [tmdbId] (or, when 0, of the person TMDB finds as [name]), in [language]
     * ("en", "pt-BR"), with what the profile may not see left out of their titles. The titles
     * have `tmdb:` ids, which [meta] opens. Needs the profile's TMDB key from the website.
     */
    fun person(tmdbId: Int, name: String, language: String, completion: (PersonSummary?, String?) -> Unit): FetchRequest =
        personPage(tmdbId, name, language, PersonCredits.AUTO, completion)

    /**
     * [person], with its rows as [credits] ([PersonCredits]) asks: the person's crew work first
     * (opened from a title's directors and writers), their acting first, or by what they are known
     * for ([PersonCredits.AUTO], as from Search's People row).
     */
    fun personPage(tmdbId: Int, name: String, language: String, credits: String, completion: (PersonSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val id = tmdbId.takeIf { it > 0 } ?: people.find(name) ?: error("Something went wrong")
        val today = localNow().date
        val preferCrew = when (credits) {
            PersonCredits.CREW -> true
            PersonCredits.CAST -> false
            else -> null
        }
        val person = people.person(id, language.ifBlank { "en" }, preferCrew, today) ?: error("Something went wrong")
        fun summaries(list: List<com.fetch.tv.data.tmdb.TmdbCredit>, withRole: Boolean) =
            list.map { MetaSummary("tmdb:${it.id}", it.type, it.title, it.poster, if (withRole) personCreditCaption(it.year, it.role) else it.year?.toString()) }
        val limits = limits()
        val approvedByImdb = approvedTmdbIds(limits)
        suspend fun allowed(list: List<MetaSummary>) = parental.filter(list, limits) { credit ->
            credit.toRef().copy(aliases = listOfNotNull(approvedByImdb[approvalTypeKey(credit.type, credit.id.removePrefix("tmdb:"))]))
        }
        PersonSummary(
            name = person.name.ifBlank { name },
            photo = person.photo,
            biography = person.biography,
            credits = allowed(summaries(person.credits, withRole = false)),
            birthday = person.birthday,
            deathday = person.deathday,
            age = com.fetch.tv.data.tmdb.PersonFilmography.age(person.birthday, person.deathday, today) ?: -1,
            placeOfBirth = person.placeOfBirth,
            knownForDepartment = person.knownFor,
            knownFor = allowed(summaries(person.knownForTitles, withRole = false)),
            movies = allowed(summaries(person.movies, withRole = true)),
            shows = allowed(summaries(person.shows, withRole = true)),
            crewFirst = person.crewFirst
        )
    }

    /** TMDB ids found for IMDb ids, by [approvalTypeKey] of the IMDb id; null when TMDB has none. */
    private val tmdbIdsOfImdb = HashMap<String, Int?>()

    /**
     * The profile's titles a parent approved by IMDb id, by [approvalTypeKey] of their TMDB id:
     * a cast page lists titles by TMDB id, so this is how an approval carries over. A handful of
     * lookups (one per approved title, kept), and none for a profile without approvals.
     */
    private suspend fun approvedTmdbIds(limits: ProfileLimits): Map<String, String> {
        val approved = limits.rules?.approvedTitles.orEmpty()
        if (approved.isEmpty() || !people.isConfigured) return emptyMap()
        val found = HashMap<String, String>()
        for (title in approved) {
            val type = if (TmdbCertifications.isSeries(title.type)) "series" else "movie"
            for (imdb in title.ids.map { it.trim().substringBefore(':') }.filter { it.startsWith("tt") }.distinct()) {
                val key = approvalTypeKey(type, imdb)
                val tmdb = if (key in tmdbIdsOfImdb) {
                    tmdbIdsOfImdb[key]
                } else {
                    try {
                        people.tmdbId(imdb, type).also { tmdbIdsOfImdb[key] = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null // Not kept: asked again next time.
                    }
                }
                if (tmdb != null) found[approvalTypeKey(type, tmdb.toString())] = imdb
            }
        }
        return found
    }

    private fun approvalTypeKey(type: String, id: String) = "${if (TmdbCertifications.isSeries(type)) "series" else "movie"}:$id"

    /** The IMDb id of a `tmdb:` [id] from a cast page; null for any other id, or when TMDB has none. */
    private suspend fun tmdbImdbId(type: String, id: String): String? {
        val tmdb = id.removePrefix("tmdb:").takeIf { id.startsWith("tmdb:") }?.toIntOrNull() ?: return null
        if (!people.isConfigured) return null
        return people.imdbId(tmdb, type)
    }

    // --- Fetch website lists on the title page ---

    /** The website shelf as last read, for one profile while it stays open. */
    private class WebsiteShelfRead(val profileId: String, val generation: Int, val at: Long, val shelf: WebsiteShelf)

    private var websiteShelfRead: WebsiteShelfRead? = null

    /**
     * Bumped by each change to the website's lists from Manage lists: a shelf read or title-page
     * edit that began before one keeps its answer to itself rather than caching lists from before.
     */
    private var websiteListRevision = 0

    /**
     * Where [id] is on the open profile's Fetch website lists: its watchlist, and each list titles
     * can be added to (smart lists can't). Fails while unpaired.
     */
    fun fetchListMembership(id: String, completion: (ListMembership?, String?) -> Unit): FetchRequest = run(completion) {
        val contentId = websiteContentIdOf(id)
        websiteShelf().second.membership(contentId)
    }

    /** Puts the title on the profile's website watchlist ([on]) or takes it off; says where it is now. */
    fun setFetchWatchlisted(type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) {
            val watchlist = websiteShelf().second.watchlist ?: error("Your Fetch website profile has no watchlist")
            setFetchListedIn(watchlist.id, type, id, name, on)
        }

    /** Puts the title on website list [listKey] (its [ListChoice.key]) or takes it off; says where it is now. */
    fun setFetchListed(listKey: String, type: String, id: String, name: String, on: Boolean, completion: (ListMembership?, String?) -> Unit): FetchRequest =
        run(completion) { setFetchListedIn(listKey, type, id, name, on) }

    private suspend fun setFetchListedIn(listId: String, type: String, id: String, name: String, on: Boolean): ListMembership {
        val contentId = websiteContentIdOf(id)
        val (profileId, shelf) = websiteShelf()
        if (!shelf.has(listId)) error(LIST_GONE)
        val generation = profileGeneration
        val revision = websiteListRevision
        val itemType = if (TmdbCertifications.isSeries(type)) "series" else "movie"
        val token = account.profileToken(profileId)
        if (on) account.client.addListItem(profileId, token, listId, itemType, contentId, name.ifBlank { null })
        else account.client.removeListItem(profileId, token, listId, itemType, contentId)
        if (generation != profileGeneration) error("Another profile was opened while this was saved")
        // Laid over the shelf as it is now: another change may have landed meanwhile.
        val current = websiteShelfRead?.takeIf { it.profileId == profileId && it.generation == generation }
        val edited = (current?.shelf ?: shelf).withListed(listId, WebsiteListItem(itemType, contentId, title = name.ifBlank { null }), on)
        // The lists changed in Manage lists meanwhile: the next read takes them as they are now.
        if (revision == websiteListRevision) websiteShelfRead = WebsiteShelfRead(profileId, generation, current?.at ?: now(), edited)
        return edited.membership(contentId)
    }

    /** The website's id for [id]: its IMDb id when it has one, else a TMDB or anime catalog id the website knows. */
    private fun websiteContentIdOf(id: String): String =
        imdbOf(id)?.let(::fetchWebsiteContentId)?.takeIf(::isFetchWebsiteImdbId) ?: fetchWebsiteContentId(id) ?: error(FETCH_NO_ID)

    /**
     * The open profile's website lists with their titles: as last read within five minutes, else
     * read now (every list but the smart ones, up to [MAX_WEBSITE_LISTS]). With its profile id.
     */
    private suspend fun websiteShelf(): Pair<String, WebsiteShelf> {
        val profileId = account.knownProfileId(currentSlot) ?: error("Pair with your Fetch website to use its lists")
        val generation = profileGeneration
        websiteShelfRead?.takeIf { it.profileId == profileId && it.generation == generation && now() - it.at < TRACKER_PULL_INTERVAL_MS }
            ?.let { return profileId to it.shelf }
        val revision = websiteListRevision
        val token = account.profileToken(profileId)
        val shelf = coroutineScope {
            val lists = account.client.lists(profileId, token).filterNot { it.isReadOnly }.take(MAX_WEBSITE_LISTS)
            WebsiteShelf(lists.map { list -> async { list to account.client.listItems(profileId, token, list.id) } }.awaitAll())
        }
        if (generation == profileGeneration && revision == websiteListRevision) websiteShelfRead = WebsiteShelfRead(profileId, generation, now(), shelf)
        return profileId to shelf
    }

    // --- Library ---

    /**
     * The Library's lists, in the Android TV's order of sources: the profile's lists on the Fetch
     * website (while paired), its Trakt watchlist and lists, Simkl's lists (Watching, Plan to
     * watch, On hold, Completed, Dropped) and MDBList's watchlist and lists (while connected), then
     * its watch history here. A source that can't be read is left out.
     */
    fun libraryLists(completion: (List<LibraryListSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        buildList {
            val profileId = account.knownProfileId(slot)
            if (profileId != null) {
                orNone { account.client.lists(profileId, account.profileToken(profileId)) }
                    .sortedBy { if (it.kind == "watchlist") 0 else 1 }
                    .forEach { add(LibraryListSummary(LibrarySources.FETCH, it.id, it.name, watchlist = it.kind == "watchlist")) }
            }
            traktShelf.get(force = false)?.let { shelf ->
                add(LibraryListSummary(LibrarySources.TRAKT, LibrarySources.WATCHLIST, "Trakt Watchlist", watchlist = true))
                shelf.lists.forEach { (list, _) -> add(LibraryListSummary(LibrarySources.TRAKT, list.id.toString(), "${list.name} · Trakt")) }
            }
            // Simkl's lists show while it's connected, even when it couldn't be read just now:
            // opening one says why.
            if (simkl.account(slot) != null) {
                SimklStatuses.ORDER.forEach { status ->
                    add(LibraryListSummary(LibrarySources.SIMKL, status, SimklStatuses.name(status), watchlist = status == SimklStatuses.PLAN_TO_WATCH))
                }
            }
            mdbListShelf.get(force = false)?.without(hiddenMdbLists(slot))?.let { shelf ->
                add(LibraryListSummary(LibrarySources.MDBLIST, LibrarySources.WATCHLIST, "MDBList Watchlist", watchlist = true))
                shelf.lists.forEach { (list, _) -> add(LibraryListSummary(LibrarySources.MDBLIST, list.key, "${list.name} · MDBList")) }
            }
            localLists(slot).forEach { add(LibraryListSummary(LibrarySources.LOCAL, it.id, it.name)) }
            add(LibraryListSummary(LibrarySources.HISTORY, LibrarySources.HISTORY, ""))
        }
    }

    /**
     * The lists the open profile can change on [source] (the Fetch website, Trakt or MDBList), for
     * Library › Manage lists: Trakt's and MDBList's as last read, the website's read now. Fails
     * while it isn't connected.
     */
    fun managedLists(source: String, completion: (ListManagement?, String?) -> Unit): FetchRequest = run(completion) {
        management(source)
    }

    /** Makes a list on [source] (the Fetch website, Trakt or MDBList) and says what the lists are now. */
    fun createLibraryList(
        source: String,
        name: String,
        description: String,
        privacy: String,
        completion: (ListManagement?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val clean = listName(name)
        when (source) {
            LibrarySources.TRAKT -> {
                checkPrivacy(privacy, ListPrivacy.TRAKT)
                var made: com.fetch.tv.data.tracking.RemoteList? = null
                traktShelf.edit({ tokens -> made = trakt.client.createList(tokens, clean, description.trim().ifEmpty { null }, privacy); true }, "") { shelf ->
                    made?.let(shelf::withList) ?: shelf
                }
                // Trakt's answer didn't say which list it made: read them again.
                if (made == null) traktShelf.get(force = true)
            }
            LibrarySources.MDBLIST -> {
                checkPrivacy(privacy, ListPrivacy.MDBLIST)
                var made: com.fetch.tv.data.mdblist.MdbListList? = null
                mdbListShelf.edit({ tokens ->
                    made = mdbList.call(tokens) { auth -> mdbList.client.createList(clean, privacy == ListPrivacy.PRIVATE, auth) }
                    true
                }, "") { shelf -> made?.let(shelf::withList) ?: shelf }
            }
            LibrarySources.FETCH -> {
                checkPrivacy(privacy, ListPrivacy.WEBSITE)
                websiteListChange { profileId, token ->
                    val made = account.client.createList(profileId, token, clean, description.trim().ifEmpty { null })
                    return@websiteListChange { lists: List<WebsiteList> -> lists.filterNot { it.id == made.id } + made }
                }
            }
            LibrarySources.LOCAL -> {
                checkPrivacy(privacy, ListPrivacy.WEBSITE)
                changeLocalLists { LocalLists.create(it, WebsiteWatchTracker.newClientWriteId(), clean, description, now()) }
            }
            else -> error(LISTS_NOT_EDITABLE)
        }
        managementAfterChange(source)
    }

    /** Renames list [id] on [source], and changes its description (the website's and Trakt's) and privacy. */
    fun updateLibraryList(
        source: String,
        id: String,
        name: String,
        description: String,
        privacy: String,
        completion: (ListManagement?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val clean = listName(name)
        when (source) {
            LibrarySources.TRAKT -> {
                checkPrivacy(privacy, ListPrivacy.TRAKT)
                val list = traktShelf.require().list(id) ?: error(LIST_GONE)
                val note = description.trim().ifEmpty { null }
                traktShelf.edit({ tokens -> trakt.client.updateList(tokens, list.id, clean, note, privacy); true }, "") { shelf ->
                    shelf.withChanged(list.copy(name = clean, description = note, privacy = privacy))
                }
            }
            LibrarySources.MDBLIST -> {
                checkPrivacy(privacy, ListPrivacy.MDBLIST)
                val list = mdbListShelf.require().ownList(id) ?: error(LIST_GONE)
                val private = privacy == ListPrivacy.PRIVATE
                mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.updateList(list.id, clean, private, auth) }; true }, "") { shelf ->
                    shelf.withChanged(list.copy(name = clean, private = private))
                }
            }
            LibrarySources.FETCH -> {
                checkPrivacy(privacy, ListPrivacy.WEBSITE)
                websiteListChange { profileId, token ->
                    val list = ownWebsiteList(profileId, token, id)
                    val note = description.trim().ifEmpty { null }
                    account.client.updateList(profileId, token, list.id, clean, note)
                    val saved = websiteListDescription(note)?.ifEmpty { null }
                    return@websiteListChange { lists: List<WebsiteList> ->
                        lists.map { if (it.id == list.id) it.copy(name = clean, description = saved) else it }
                    }
                }
            }
            LibrarySources.LOCAL -> {
                checkPrivacy(privacy, ListPrivacy.WEBSITE)
                changeLocalLists { LocalLists.update(it, id, clean, description, now()) }
            }
            else -> error(LISTS_NOT_EDITABLE)
        }
        managementAfterChange(source)
    }

    /** Deletes list [id] on [source], with its titles. */
    fun deleteLibraryList(source: String, id: String, completion: (ListManagement?, String?) -> Unit): FetchRequest = run(completion) {
        when (source) {
            LibrarySources.TRAKT -> {
                val list = traktShelf.require().list(id) ?: error(LIST_GONE)
                traktShelf.edit({ tokens -> trakt.client.deleteList(tokens, list.id); true }, "") { it.without(list.id) }
            }
            LibrarySources.MDBLIST -> {
                val list = mdbListShelf.require().ownList(id) ?: error(LIST_GONE)
                mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.deleteList(list.id, auth) }; true }, "") { it.without(list.key) }
            }
            LibrarySources.FETCH -> websiteListChange { profileId, token ->
                // The profile's collection can't be deleted: the website says why.
                val list = ownWebsiteList(profileId, token, id)
                account.client.deleteList(profileId, token, list.id)
                return@websiteListChange { lists: List<WebsiteList> -> lists.filterNot { it.id == list.id } }
            }
            LibrarySources.LOCAL -> changeLocalLists { LocalLists.delete(it, id) }
            else -> error(LISTS_NOT_EDITABLE)
        }
        managementAfterChange(source)
    }

    /**
     * Moves Trakt list [id] one place earlier ([up]) or later among all the profile's lists (Home
     * shows only the first [MAX_TRAKT_LISTS]). MDBList's lists have no order of their own.
     */
    fun moveLibraryList(source: String, id: String, up: Boolean, completion: (ListManagement?, String?) -> Unit): FetchRequest = run(completion) {
        if (source == LibrarySources.LOCAL) {
            changeLocalLists { LocalLists.move(it, id, up) }
            return@run management(source)
        }
        if (source != LibrarySources.TRAKT) error("These lists can't be put in order")
        val list = traktShelf.require().list(id) ?: error(LIST_GONE)
        var order = emptyList<Long>()
        traktShelf.edit({ tokens ->
            // Trakt's order covers every list, not only those read for Home.
            val all = trakt.client.lists(tokens).map { it.id }
            order = all.moved(list.id, up)
            if (order != all) trakt.client.reorderLists(tokens, order)
            true
        }, "") { it.ordered(order) }
        management(source)
    }

    private suspend fun management(source: String): ListManagement = when (source) {
        LibrarySources.TRAKT -> traktShelf.require().management()
        LibrarySources.MDBLIST -> mdbListShelf.require().management()
        LibrarySources.FETCH -> {
            val profileId = websiteProfileId()
            val generation = profileGeneration
            val lists = account.client.lists(profileId, account.profileToken(profileId))
            if (generation == profileGeneration) websiteManagedRead = WebsiteManagedRead(profileId, generation, lists)
            websiteManagement(lists)
        }
        LibrarySources.LOCAL -> localManagement(localLists(currentSlot))
        else -> error(LISTS_NOT_EDITABLE)
    }

    // --- Local lists ---

    /** The open profile's lists kept on this Apple TV ([LocalLists]), in the order they show. */
    private fun localLists(slot: Int): List<LocalList> = LocalLists.decode(files.read(DeviceProfile.folderOf(slot) + LocalLists.FILE))

    /** Changes the open profile's local lists with [change]; a change that fails (a list gone, no name) saves nothing. */
    private fun changeLocalLists(change: (List<LocalList>) -> List<LocalList>) {
        val slot = currentSlot
        val changed = try {
            LocalLists.sanitize(change(localLists(slot)))
        } catch (e: IllegalArgumentException) {
            error(e.message ?: LIST_GONE)
        }
        files.write(DeviceProfile.folderOf(slot) + LocalLists.FILE, if (changed.isEmpty()) null else LocalLists.encode(changed))
        localListsRevision++
    }

    /** Bumped with each change to a profile's local lists, for screens showing them to read them again. */
    var localListsRevision: Int = 0
        private set

    /**
     * Whether the open profile keeps its lists on this Apple TV, as the Android TV's local
     * library does for a profile with no Fetch website account: Library › Manage lists offers
     * "This Apple TV" ([LibrarySources.LOCAL]) then. Lists made before pairing still show after it.
     */
    fun usesLocalLists(): Boolean = account.knownProfileId(currentSlot) == null

    /**
     * Where a title is among the open profile's local lists, for the title page's Lists button:
     * each list ([ListChoice.key] is its id). There is no watchlist of its own.
     */
    fun localListMembership(type: String, id: String): ListMembership {
        val lists = localLists(currentSlot)
        val on = LocalLists.membership(lists, id, type)
        return ListMembership(false, lists.mapIndexed { index, list -> ListChoice(index.toLong(), list.name, on[list.id] == true, key = list.id) })
    }

    /**
     * Puts the title on local list [listId] or takes it off, and says where it is now; null when
     * that list isn't there any more (nothing changes then).
     */
    fun setLocalListed(listId: String, type: String, id: String, name: String, poster: String?, on: Boolean): ListMembership? {
        val lists = localLists(currentSlot)
        if (lists.none { it.id == listId }) return null
        val item = LocalListItem(id = id, type = type, name = name, poster = poster ?: metas[id]?.poster, releaseInfo = metas[id]?.releaseInfo)
        changeLocalLists { LocalLists.applyMembership(it, item, mapOf(listId to on), now()) }
        return localListMembership(type, id)
    }

    /** The website's lists as Manage lists last read them, with its own changes since edited in. */
    private class WebsiteManagedRead(val profileId: String, val generation: Int, val lists: List<WebsiteList>)

    private var websiteManagedRead: WebsiteManagedRead? = null

    /**
     * The lists after a change that went through: the website's lists read again, or, when that
     * read fails, as last read with the change edited in. The change is done either way, so it is
     * never reported as failed (and saved again) because only the read after it failed.
     */
    private suspend fun managementAfterChange(source: String): ListManagement {
        if (source != LibrarySources.FETCH) return management(source)
        return try {
            management(source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val known = websiteManagedRead?.takeIf { it.profileId == account.knownProfileId(currentSlot) && it.generation == profileGeneration }
                ?: throw e
            websiteManagement(known.lists)
        }
    }

    private fun websiteProfileId(): String = account.knownProfileId(currentSlot) ?: error("Pair with your Fetch website to use its lists")

    /**
     * Changes the open profile's website lists with [change], which says how the change edits the
     * lists. The title page's copy of them is dropped, and a read of it begun before the change
     * can't put it back, so it reads them again; Manage lists' copy is edited. A profile opened
     * meanwhile is said to have been.
     */
    private suspend fun websiteListChange(change: suspend (profileId: String, token: String?) -> (List<WebsiteList>) -> List<WebsiteList>) {
        val profileId = websiteProfileId()
        val generation = profileGeneration
        val edit = try {
            change(profileId, account.profileToken(profileId))
        } finally {
            // Even a change that failed may have landed: read the lists again either way.
            websiteListRevision++
            websiteShelfRead = null
        }
        if (generation != profileGeneration) error("Another profile was opened while this was saved")
        websiteManagedRead = websiteManagedRead
            ?.takeIf { it.profileId == profileId && it.generation == generation }
            ?.let { WebsiteManagedRead(profileId, generation, edit(it.lists)) }
    }

    /** List [id] among the profile's own website lists (not its watchlist), read now. */
    private suspend fun ownWebsiteList(profileId: String, token: String?, id: String): WebsiteList =
        account.client.lists(profileId, token).firstOrNull { it.id == id && it.kind != WebsiteShelf.WATCHLIST } ?: error(LIST_GONE)

    private fun listName(name: String): String = name.trim().ifEmpty { error("Give the list a name") }

    private fun checkPrivacy(privacy: String, options: List<String>) {
        if (privacy !in options) error("That privacy isn't one this service has")
    }

    /**
     * The titles of one Library list, in the list's own order (the history: newest first), with
     * what the profile may not see taken out. Put in order and filtered with [arrangeLibrary].
     */
    fun libraryItems(source: String, listId: String, completion: (List<LibraryItemSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val items: List<LibraryItemSummary> = when (source) {
            LibrarySources.FETCH -> {
                val profileId = account.knownProfileId(slot) ?: error("Pair with your Fetch website to see its lists")
                account.client.listItems(profileId, account.profileToken(profileId), listId).map { item ->
                    val type = if (TmdbCertifications.isSeries(item.type)) "series" else "movie"
                    libraryItem(item.imdbId, type, item.title ?: item.metadata?.name, item.metadata?.poster, item.metadata?.year,
                        item.addedAt?.let(::parseIsoInstantMillis))
                }
            }
            LibrarySources.TRAKT -> {
                val shelf = traktShelf.get(force = false) ?: error("Trakt isn't connected")
                val listed = if (listId == LibrarySources.WATCHLIST) shelf.watchlist else shelf.lists.firstOrNull { it.first.id.toString() == listId }?.second.orEmpty()
                listed.map {
                    libraryItem(it.imdbId, if (it.type == TrackedItem.TYPE_MOVIE) "movie" else "series", it.title, it.poster, it.year, it.addedAtEpochMs)
                }
            }
            LibrarySources.SIMKL -> {
                val shelf = simklShelf.get(force = false) ?: error("Simkl isn't connected")
                shelf.byStatus[listId].orEmpty().map {
                    libraryItem(it.imdbId, if (it.type == TrackedItem.TYPE_MOVIE) "movie" else "series", it.title, it.poster, it.year, it.addedAtEpochMs)
                }
            }
            LibrarySources.MDBLIST -> {
                val shelf = mdbListShelf.get(force = false) ?: error("MDBList isn't connected")
                val listed = if (listId == LibrarySources.WATCHLIST) shelf.watchlist else shelf.lists.firstOrNull { it.first.key == listId }?.second.orEmpty()
                listed.mapNotNull { item ->
                    val imdb = item.imdb ?: return@mapNotNull null
                    libraryItem(imdb, if (item.type == "movie") "movie" else "series", item.title, item.poster, item.year, item.listedAt.takeIf { it > 0 })
                }
            }
            LibrarySources.LOCAL -> {
                val list = localLists(slot).firstOrNull { it.id == listId } ?: error(LIST_GONE)
                list.items.map { item ->
                    val type = if (TmdbCertifications.isSeries(item.type)) "series" else "movie"
                    libraryItem(item.id, type, item.name.ifBlank { null }, item.poster, item.releaseInfo?.take(4)?.toIntOrNull(), item.addedAt.takeIf { it > 0 })
                }
            }
            LibrarySources.IN_PROGRESS -> inProgressItems(progress) { id -> metahubPoster(id).takeIf { id.startsWith("tt") } }
            else -> watchHistory(progress) { id -> metahubPoster(id).takeIf { id.startsWith("tt") } }
        }
        parental.filter(items, limits()) { TitleRef(it.id, it.type) }
    }

    /**
     * Takes [id] off Library list [listId] of [source] (its [LibraryListSummary]): the website's
     * lists, Trakt's and MDBList's watchlist and own lists, as the title page's list buttons do;
     * a title in progress off Continue Watching. Simkl's lists take a title off by clearing its
     * history and rating there too, so the app asks first. Fails for a list that can't be changed
     * (MDBList's dynamic lists, the watch history).
     */
    fun removeFromLibraryList(source: String, listId: String, type: String, id: String, name: String, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { setLibraryListed(source, listId, type, id, name, on = false) }

    /**
     * Puts [id] on Library list [listId] of [source], as the Android TV's selection-mode Add to
     * list and Move to list do (Move then takes it off the list it was on with
     * [removeFromLibraryList]): the website's lists, Trakt's and MDBList's watchlist and own
     * lists, Simkl's Plan to watch. Fails for a list that can't take titles (Simkl's other
     * lists, MDBList's dynamic lists, In progress, the watch history).
     */
    fun addToLibraryList(source: String, listId: String, type: String, id: String, name: String, completion: (Boolean?, String?) -> Unit): FetchRequest =
        run(completion) { setLibraryListed(source, listId, type, id, name, on = true) }

    private suspend fun setLibraryListed(source: String, listId: String, type: String, id: String, name: String, on: Boolean): Boolean {
        val kind = if (TmdbCertifications.isSeries(type)) "series" else "movie"
        when (source) {
            LibrarySources.FETCH -> setFetchListedIn(listId, kind, id, name, on = on)
            LibrarySources.TRAKT -> {
                val (tracked, item) = traktItem(kind, id, name)
                if (listId == LibrarySources.WATCHLIST) {
                    traktShelf.edit({ tokens -> trakt.client.setWatchlisted(tokens, tracked, on) }, TRAKT_UNKNOWN_TITLE) { it.withWatchlisted(item, on) }
                } else {
                    val list = listId.toLongOrNull() ?: error(LIBRARY_LIST_FIXED)
                    traktShelf.edit({ tokens -> trakt.client.setListed(tokens, list, tracked, on) }, TRAKT_UNKNOWN_TITLE) { it.withListed(list, item, on) }
                }
            }
            LibrarySources.MDBLIST -> {
                val item = mdbListItem(kind, id, name)
                if (listId == LibrarySources.WATCHLIST) {
                    mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.setMember(MdbListList.WATCHLIST, item, on, auth) }; true }, MDBLIST_UNKNOWN_TITLE) {
                        it.withWatchlisted(item, on)
                    }
                } else {
                    val shelf = mdbListShelf.require()
                    val listed = shelf.lists.firstOrNull { it.first.key == listId }?.first ?: error(LIST_GONE)
                    val list = shelf.list(listed.id) ?: error(LIBRARY_LIST_FIXED)
                    mdbListShelf.edit({ tokens -> mdbList.call(tokens) { auth -> mdbList.client.setMember(list, item, on, auth) }; true }, MDBLIST_UNKNOWN_TITLE) {
                        it.withListed(listed.id, item, on)
                    }
                }
            }
            LibrarySources.SIMKL -> {
                if (on && listId != SimklStatuses.PLAN_TO_WATCH) error(LIBRARY_LIST_FIXED)
                val imdb = imdbOf(id) ?: error(SIMKL_NO_IMDB)
                val trackedKind = if (kind == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES
                val ids = setOf(id, imdb)
                simklShelf.edit({ tokens -> simkl.client.setWatchlisted(tokens, TrackedItem(imdb, trackedKind, title = name), on = on); true }, SIMKL_NO_IMDB) {
                    it.withStatus(RemoteListItem(imdb, trackedKind, name, null, now()), ids, if (on) SimklStatuses.PLAN_TO_WATCH else null)
                }
            }
            LibrarySources.IN_PROGRESS -> if (on || !hideFromContinueWatching(id)) error(LIBRARY_LIST_FIXED)
            else -> error(LIBRARY_LIST_FIXED)
        }
        return true
    }

    /**
     * Marks [id] watched or unwatched from the Library, as its page's "Mark as watched" does
     * ([setWatched]: here at once, then the website and connected trackers): a movie, or every
     * episode of a show that has aired. Reads the title's page first when it isn't open.
     */
    fun setLibraryWatched(type: String, id: String, watched: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = metas[id] ?: loadMeta(type, id)
        val episodes = if (TmdbCertifications.isSeries(meta.rawType)) {
            (if (watched) meta.watchableEpisodes() else meta.videos.filter { it.season != null && it.episode != null }).map { it.id }
        } else emptyList()
        if (TmdbCertifications.isSeries(meta.rawType) && episodes.isEmpty()) error("Something went wrong")
        setWatched(meta.id, episodes, watched) ?: error("Something went wrong")
        true
    }

    /** [items] of [type] ("all", "movie", "series"), [watched] ("all", "watched", "unwatched"), sorted by [sort] ([LibrarySorts]). */
    fun arrangeLibrary(items: List<LibraryItemSummary>, type: String, sort: String, watched: String): List<LibraryItemSummary> =
        com.fetch.tv.kit.arrangeLibrary(items, type, sort, watched)

    private fun libraryItem(id: String, type: String, name: String?, poster: String?, year: Int?, addedAt: Long?) = LibraryItemSummary(
        id = id,
        type = type,
        name = name ?: "",
        poster = poster ?: metahubPoster(id).takeIf { id.startsWith("tt") },
        year = year ?: 0,
        addedAt = addedAt ?: 0L,
        watched = isWatched(progress, id, type)
    )

    // --- Parental: kids rules and screen time ---

    // --- Not interested and Hide watched ---

    /** Hidden titles changed here, by profile slot, until the website has the change (or a profile opens). */
    private val hiddenBySlot = HashMap<Int, JsonObject>()

    /** Hidden-title edits not yet on the website, by profile slot. */
    private val hiddenPending = HashMap<Int, PendingHiddenEdits>()

    /** One hidden-titles save at a time, in the order made, so a quick on-then-off ends off. */
    private val hiddenSaveLock = Mutex()

    /** The profile's `hidden_titles` feature: the website's while paired, else this device's. */
    private fun hiddenFeature(slot: Int = currentSlot): JsonObject = hiddenBySlot[slot]
        ?: if (account.knownProfileId(slot) != null) HiddenTitles.feature(account.settings(slot).settings)
        else files.read(DeviceProfile.folderOf(slot) + HIDDEN_TITLES_FILE)
            ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        ?: JsonObject(emptyMap())

    private fun hiddenState() = HiddenTitles.read(hiddenFeature())

    /** The profile's "Not interested" titles, newest first, for Settings to restore. */
    fun hiddenTitles(): List<HiddenTitleSummary> = hiddenState().titles

    /** Watched movies and finished shows leave Home's addon rows and View all. */
    fun hideWatched(): Boolean = hiddenState().hideWatched

    /**
     * [items] without the profile's "Not interested" titles: for Search and More like this, as
     * on the Android TV (someone who searches for a title wants to find it, watched or not).
     */
    fun visibleSuggestions(items: List<MetaSummary>): List<MetaSummary> {
        val titles = hiddenState().titles
        if (titles.isEmpty()) return items
        return items.filterNot { item -> titles.any { HiddenTitles.matches(it, item.id, item.type) } }
    }

    /** See all's Year choices: this year, the last decades, then everything before them. */
    fun seeAllYears(): List<DiscoverYear> =
        DiscoverRules.yearRanges(Clock.System.todayIn(TimeZone.currentSystemDefault()).year).map { DiscoverYear.of(it) }

    /** See all's Rating choices (lowest IMDb rating kept). */
    fun seeAllRatings(): List<Int> = DiscoverRules.RATING_THRESHOLDS

    /**
     * See all's filters on the titles already loaded, as the Android TV's (#651): [year] (null for
     * any), [minRating] (0 for any), [sort] (0 catalog order, 1 highest rated, 2 newest, 3 title)
     * and [hideWatched], which leaves out watched movies and caught-up shows.
     */
    fun seeAllFilter(items: List<MetaSummary>, year: DiscoverYear?, minRating: Int, sort: Int, hideWatched: Boolean): List<MetaSummary> {
        val filters = DiscoverFilters(
            yearRange = year?.toRange(),
            minRating = minRating.takeIf { it > 0 },
            sort = DiscoverSort.entries.getOrElse(sort) { DiscoverSort.CATALOG },
            hideWatched = hideWatched
        )
        return DiscoverRules.filterLoaded(
            items,
            filters,
            year = { DiscoverRules.firstYear(it.releaseInfo) },
            rating = { it.imdbRating?.trim()?.toDoubleOrNull() },
            title = { it.name },
            isWatched = { isWatched(progress, it.id, if (it.type == "movie") "movie" else "series") }
        )
    }

    /**
     * [items] without "Not interested" titles and, with Hide watched, watched movies and caught-up
     * shows: for Home's addon rows and View all. Continue Watching, the library and the
     * profile's own lists keep them, as on the Android TV.
     */
    fun visibleCatalogTitles(items: List<MetaSummary>): List<MetaSummary> {
        val state = hiddenState()
        if (state.titles.isEmpty() && !state.hideWatched) return items
        return items.filterNot { item ->
            state.titles.any { HiddenTitles.matches(it, item.id, item.type) } ||
                (state.hideWatched && isWatched(progress, item.id, if (item.type == "movie") "movie" else "series"))
        }
    }

    /** Hides [meta] from suggestions. True once the website has it (always, unpaired). */
    fun notInterested(meta: MetaSummary, completion: (Boolean?, String?) -> Unit): FetchRequest =
        editHidden(completion) { HiddenTitles.hide(it, HiddenTitleSummary(listOf(meta.id), meta.type, meta.name, meta.poster, now())) }

    /** Brings [title] back. */
    fun restoreHiddenTitle(title: HiddenTitleSummary, completion: (Boolean?, String?) -> Unit): FetchRequest =
        editHidden(completion) { HiddenTitles.restore(it, title) }

    fun setHideWatched(hide: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest =
        editHidden(completion) { HiddenTitles.withHideWatched(it, hide) }

    /**
     * Changes the profile's hidden titles: here at once, and on the website while paired, where
     * the Android TV reads them too; unpaired, in this device's file.
     */
    private fun editHidden(completion: (Boolean?, String?) -> Unit, edit: (JsonObject) -> JsonObject): FetchRequest {
        // Here at once, before this returns: the screens filter by it straight away.
        val slot = currentSlot
        val edited = edit(hiddenFeature(slot))
        if (account.knownProfileId(slot) == null) {
            files.write(DeviceProfile.folderOf(slot) + HIDDEN_TITLES_FILE, edited.toString())
            return run(completion) { true }
        }
        hiddenBySlot[slot] = edited
        hiddenPending.getOrPut(slot) { PendingHiddenEdits() }.add(edit)
        return saveHidden(slot, completion)
    }

    private fun saveHidden(slot: Int, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        hiddenSaveLock.withLock {
            val pending = hiddenPending[slot] ?: return@withLock true
            // An earlier save already took this edit with it.
            if (pending.isEmpty()) return@withLock true
            val edits = pending.toSend()
            val generation = profileGeneration
            // Every edit not yet there, on the website's current copy, so a change from another
            // TV meanwhile stays and one whose save failed isn't lost.
            val saved = account.editSettings(slot) { settings ->
                HiddenTitles.withFeature(settings, applyHiddenEdits(HiddenTitles.feature(settings), edits))
            }
            if (saved && generation == profileGeneration && hiddenPending[slot] === pending && pending.settled(edits.size)) {
                hiddenPending.remove(slot)
                hiddenBySlot.remove(slot)
            }
            saved
        }
    }

    // --- Play queue ---

    /**
     * The queue as changed on this device, by profile slot, until the website has every change
     * (or a profile opens), with the website profile it belongs to: a slot whose profile was
     * replaced doesn't read the old one's queue.
     */
    private val queueBySlot = HashMap<Int, Pair<String, List<EpisodeQueueItem>>>()

    /** Queue edits not yet on the website, by profile slot, in the order made. */
    private val queuePending = HashMap<Int, PendingEdits<List<EpisodeQueueItem>>>()

    /** One queue save at a time, in the order made, so a Clear can't land after its Undo. */
    private val queueSaveLock = Mutex()

    private fun queueItems(slot: Int = currentSlot): List<EpisodeQueueItem> {
        val profileId = account.knownProfileId(slot)
            ?: return EpisodeQueue.decode(files.read(DeviceProfile.folderOf(slot) + QUEUE_FILE))
        return queueBySlot[slot]?.takeIf { it.first == profileId }?.second
            ?: EpisodeQueue.from(account.settings(slot).settings)
    }

    /**
     * The profile's play queue, as the Android TV keeps it: what was added by hand from Continue
     * Watching, and the next episode autoplay would play. Synced through the website while paired.
     */
    fun queue(): List<QueueSummary> = queueItems().map { it.toSummary() }

    /**
     * Changes the queue: at once on this device, and while paired in the profile's settings on the
     * website, where every edit not yet saved is applied to the website's own copy, in order (so a
     * change from another device stays, and one whose save failed goes with the next). Unpaired,
     * in this device's file, read back to be sure it was kept. True once saved.
     */
    private suspend fun editQueue(edit: (List<EpisodeQueueItem>) -> List<EpisodeQueueItem>): Boolean {
        val slot = currentSlot
        val profileId = account.knownProfileId(slot)
        if (profileId == null) {
            val path = DeviceProfile.folderOf(slot) + QUEUE_FILE
            val after = edit(queueItems(slot))
            // An empty queue is written as `[]`, not deleted: a failed delete would read back as
            // the null it wanted, and report a save that didn't happen.
            val text = EpisodeQueue.encode(after)
            files.write(path, text)
            return files.read(path) == text
        }
        queueBySlot[slot] = profileId to edit(queueItems(slot))
        queuePending.getOrPut(slot) { PendingEdits() }.add(edit)
        return queueSaveLock.withLock {
            val pending = queuePending[slot] ?: return@withLock true
            // An earlier save already took this edit with it.
            if (pending.isEmpty()) return@withLock true
            val edits = pending.toSend()
            val generation = profileGeneration
            val saved = account.editSettings(slot) { settings ->
                EpisodeQueue.with(settings, edits.fold(EpisodeQueue.from(settings)) { items, step -> step(items) })
            }
            if (saved && generation == profileGeneration && queuePending[slot] === pending && pending.settled(edits.size)) {
                queuePending.remove(slot)
                queueBySlot.remove(slot)
            }
            saved
        }
    }

    /** Puts Continue Watching's [item] (its episode, or the movie) at the end of the queue. True once saved. */
    fun addToQueue(item: ProgressSummary, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val queued = EpisodeQueueItem(
            contentId = item.contentId,
            contentType = item.contentType,
            videoId = item.videoId,
            name = item.name,
            season = item.season.takeIf { it > 0 },
            episode = item.episode.takeIf { item.season > 0 },
            episodeTitle = item.episodeTitle,
            poster = item.poster,
            backdrop = item.background,
            addedAtMs = now()
        )
        editQueue { EpisodeQueue.added(it, queued) }
    }

    fun removeFromQueue(videoId: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editQueue { EpisodeQueue.removed(it, videoId) }
    }

    /** One place sooner ([up]) or later. */
    fun moveInQueue(videoId: String, up: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editQueue { EpisodeQueue.moved(it, videoId, up) }
    }

    /** Undo: [items], in order, back from [index] on, in one change. */
    fun restoreToQueue(items: List<QueueSummary>, index: Int, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editQueue { queue -> items.foldIndexed(queue) { offset, current, item -> EpisodeQueue.restored(current, item.item, index + offset) } }
    }

    /**
     * Clear all: the entries shown ([videoIds]). One another device added meanwhile stays, so
     * Undo can put back everything Clear all took.
     */
    fun clearQueue(videoIds: List<String>, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editQueue { queue -> queue.filterNot { it.videoId in videoIds } }
    }

    /** A video started playing: out of the queue, as on the Android TV. */
    fun queueStarted(videoId: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        editQueue { EpisodeQueue.removed(it, videoId) }
    }

    /**
     * The episode autoplay would play after this one ([next] of the show [contentId]) leads the
     * queue, replacing autoplay's older pick for the show, as on the Android TV.
     */
    fun seedQueue(
        contentId: String,
        contentType: String,
        name: String,
        poster: String?,
        backdrop: String?,
        next: EpisodeSummary,
        completion: (Boolean?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val seed = EpisodeQueueItem(
            contentId = contentId,
            contentType = contentType,
            videoId = next.id,
            name = name,
            season = next.season,
            episode = next.episode,
            episodeTitle = next.title.takeIf { it.isNotBlank() },
            poster = poster,
            backdrop = backdrop,
            addedAtMs = now()
        )
        editQueue { EpisodeQueue.seeded(it, seed) }
    }

    // --- Home filter ---

    /** Home's filter chosen on this device, by profile slot, until the website has it (or a profile opens). */
    private val homeFilterBySlot = HashMap<Int, String>()

    /**
     * Home's filter for the profile (a `HomeFilter` name): the one chosen here, else the
     * profile's synced one while paired, else the one kept on this device.
     */
    fun homeFilter(): String = homeFilterBySlot[currentSlot]
        ?: if (account.knownProfileId(currentSlot) != null) HomeFilter.from(account.settings(currentSlot).settings)
        else HomeFilter.fromStored(files.read(DeviceProfile.folderOf(currentSlot) + HOME_FILTER_FILE)?.trim())

    /**
     * Chooses Home's filter: kept on this device straight away, and saved in the profile's
     * settings on the website while paired, where the Android TV reads it too. True once saved.
     */
    fun setHomeFilter(filter: String, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val stored = HomeFilter.fromStored(filter)
        homeFilterBySlot[slot] = stored
        files.write(DeviceProfile.folderOf(slot) + HOME_FILTER_FILE, stored.takeIf { it != HomeFilter.ALL })
        if (account.knownProfileId(slot) == null) return@run true
        val saved = account.editSettings(slot) { settings -> HomeFilter.with(settings, stored) }
        // Saved, the website's copy is the one to follow (the Android TV may change it later).
        if (saved && homeFilterBySlot[slot] == stored) homeFilterBySlot.remove(slot)
        saved
    }

    /**
     * The rows Home can show, in Home's order, each with whether the profile's Home layout shows
     * it, as the Android TV's Customise Home: folders shown above the catalogs, the pinned rows,
     * then the built-in rows, the addons' catalogs and the other folders as the layout has them.
     * Needs a paired profile, as the layout is kept on the website.
     */
    fun homeRows(completion: (List<HomeRowChoice>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val profileId = account.knownProfileId(slot) ?: error(HOME_ROWS_NOT_PAIRED)
        // Read afresh, so a row hidden on another device since shows as it is.
        account.pullLayoutAndSettings(slot)
        if (pinSlot(slot) != slot) quietly { account.pullLayoutAndSettings(pinSlot(slot)) }
        val collections = orderCollections(CollectionsCodec.parse(account.client.collections(profileId, account.profileToken(profileId)).collections))
        if (slot != currentSlot) error("The profile changed. Open Home rows again.")
        collectionsBySlot[slot] = collections
        homeRowChoices(slot, collections)
    }

    private fun homeRowChoices(slot: Int, collections: List<FetchCollection>): List<HomeRowChoice> {
        val layout = account.homeLayout(slot)
        val follow = layout().followAddonsOrder
        val catalogs = DeviceHomeRows.placed(browsable(), ::homeRowKey, layout, follow).associateBy { homeRowKey(it.row) }
        val folders = collections.associateBy { DeviceHomeRows.collectionRowKey(it.id) }
        val arranged = arrangedHomeRows(slot, collections)
        val pins = homeRowPins()
        val pinned = arranged.filter { it.pinKey in pins }.mapTo(HashSet()) { it.key }
        val rows = HomeRowOrder.withPins(arranged, pins)
        fun choice(row: HomeRowOrder.Row): HomeRowChoice? {
            val shown = !DeviceHomeRows.isHidden(layout, row.key)
            val at = rows.indexOf(row)
            val isPinned = row.key in pinned
            fun canMove(by: Int): Boolean = if (isPinned) rows.getOrNull(at + by)?.key in pinned
            else HomeRowOrder.moved(arranged, row.key, by, pinned, follow) != null
            catalogs[row.key]?.let { placed ->
                val (addon, descriptor) = placed.row
                return HomeRowChoice(
                    row.key, placed.title ?: descriptor.name.replaceFirstChar { it.uppercase() }, catalogTypeLabel(descriptor.apiType) ?: "Catalog",
                    addon.displayName, shown, pinned = isPinned, canMoveUp = canMove(-1), canMoveDown = canMove(1),
                )
            }
            folders[row.key]?.let {
                return HomeRowChoice(row.key, it.title, "Folder row", null, shown, pinned = isPinned, canMoveUp = canMove(-1), canMoveDown = canMove(1))
            }
            val (name, kind) = BUILT_IN_ROW_NAMES[row.key] ?: return null
            return HomeRowChoice(row.key, name, kind, null, shown, builtIn = true, pinned = isPinned, canMoveUp = canMove(-1), canMoveDown = canMove(1))
        }
        val onTop = collections.filter { it.pinToTop }.map {
            val key = DeviceHomeRows.collectionRowKey(it.id)
            HomeRowChoice(key, it.title, "Folder row", null, !DeviceHomeRows.isHidden(layout, key), canPin = false)
        }
        return onTop + rows.mapNotNull(::choice)
    }

    /** Home's rows as the layout arranges them ([HomeRowOrder]), without the folders shown above the catalogs or the pins. */
    private fun arrangedHomeRows(slot: Int, collections: List<FetchCollection>): List<HomeRowOrder.Row> = HomeRowOrder.arranged(
        browsable().map { (addon, descriptor) -> HomeRowOrder.Row.catalog(addon.id, descriptor.apiType, descriptor.id) },
        collections.filterNot { it.pinToTop }.map { HomeRowOrder.Row.collection(it.id) },
        account.homeLayout(slot).rows,
        layout().followAddonsOrder,
    )

    /** The profile whose pins [slot] uses: the main one's while it uses that profile's addons, as on the Android TV. */
    private fun pinSlot(slot: Int): Int = if (account.isPaired) account.addonsSlot(slot) else slot

    private fun homeRowPins(): List<String> {
        val slot = pinSlot(currentSlot)
        return SyncedHomeRowPins.from(if (account.isPaired) account.settings(slot).settings else deviceSettings.read(slot))
    }

    /**
     * What Home shows, top to bottom: [rows] (each row Home loaded), [collections] and the built-in
     * rows by the profile's layout and pins. A row the layout has no place for (a filter row, a
     * tracker's list, a media server's library) stays after the one it follows in [rows]; those
     * with none before them go, after [HomeSectionKeys.SUGGESTIONS], ahead of the first catalog
     * or folder that isn't pinned.
     */
    fun homeSections(rows: List<CatalogRow>, collections: List<CollectionSummary>): List<HomeSection> {
        val slot = currentSlot
        val arranged = arrangedHomeRows(slot, collectionsBySlot[slot].orEmpty())
        val pins = homeRowPins()
        val byCatalog = arranged.filter { it.addonId != null }.mapTo(HashSet()) { it.key }
        val leading = ArrayList<HomeSection>()
        val groups = LinkedHashMap<String, MutableList<HomeSection>>()
        var group: MutableList<HomeSection> = leading
        for (row in rows) {
            val key = chartKey(row.catalog)
            if (key in byCatalog) group = groups.getOrPut(key) { ArrayList() }
            group += HomeSection("$key#${row.title}", row = row)
        }
        val shownFolders = collections.associateBy { DeviceHomeRows.collectionRowKey(it.id) }
        val out = ArrayList<HomeSection>()
        collections.filter { it.pinned }.forEach { out += HomeSection(DeviceHomeRows.collectionRowKey(it.id), collection = it) }
        var suggested = false
        fun suggestions() {
            if (suggested) return
            suggested = true
            out += HomeSection(HomeSectionKeys.SUGGESTIONS)
            out += leading
        }
        for (row in HomeRowOrder.withPins(arranged, pins)) {
            val builtIn = row.key in HomeRowOrder.BUILT_IN
            if (!builtIn && row.pinKey !in pins) suggestions()
            when {
                builtIn -> out += HomeSection(row.key)
                row.key in groups -> out += groups.getValue(row.key)
                else -> shownFolders[row.key]?.takeIf { !it.pinned }?.let { out += HomeSection(row.key, collection = it) }
            }
        }
        suggestions()
        return out
    }

    /** Pins Home's row [key] below the rows already pinned, or unpins it, for every device of the profile. */
    fun toggleHomeRowPin(key: String, completion: (List<HomeRowChoice>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val collections = collectionsBySlot[slot].orEmpty()
        val row = arrangedHomeRows(slot, collections).firstOrNull { it.key == key } ?: error("Unknown row")
        if (!editPins(slot) { SyncedHomeRowPins.withToggled(it, row.pinKey) }) error("Couldn’t save. Try again.")
        homeRowChoices(slot, collections)
    }

    /** Whether [catalog]'s row on Home can be pinned: an addon's catalog, not a list, a server's library or a filter row. */
    fun canPinHomeRow(catalog: CatalogSummary): Boolean = homeRowKeyOf(catalog).let { key -> browsable().any { homeRowKey(it) == key } }

    fun isHomeRowPinned(catalog: CatalogSummary): Boolean =
        HomeRowOrder.Row.catalog(catalog.addonId, catalog.type, catalog.id).pinKey in homeRowPins()

    /** [catalog]'s key for [toggleHomeRowPin]. */
    fun homeRowKeyOf(catalog: CatalogSummary): String = chartKey(catalog)

    private suspend fun editPins(slot: Int, edit: (JsonObject) -> JsonObject): Boolean =
        if (account.isPaired) account.editSettings(pinSlot(slot), edit) else deviceSettings.edit(slot, edit)

    private fun homeRowKey(row: Pair<Addon, CatalogDescriptor>): String =
        DeviceHomeRows.addonRowKey(row.first.id, row.second.apiType, row.second.id)

    /**
     * Shows or hides Home's row [key] ([HomeRowChoice.key]) on the profile's Home layout on the
     * website, where the Android TV and the website read it too, and here once saved. The rows
     * the layout doesn't name yet are named where they show now, so nothing else moves. Answers
     * the rows as they are now.
     */
    fun setHomeRowShown(key: String, shown: Boolean, completion: (List<HomeRowChoice>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        if (account.knownProfileId(slot) == null) error(HOME_ROWS_NOT_PAIRED)
        val collections = collectionsBySlot[slot].orEmpty()
        val placedHere = homeRowChoices(slot, collections).map { it.key }
        if (!account.editHomeLayout(slot) { rows -> DeviceHomeRows.withShown(rows, key, shown, placedHere) }) error(HOME_ROWS_NOT_PAIRED)
        homeRowChoices(slot, collections)
    }

    /**
     * Moves Home's row [key] one place up ([by] -1) or down (+1), as the Android TV's Customise
     * Home: a pinned row among the pins (synced settings), any other on the profile's Home layout
     * on the website, whose own rows keep their places. With Follow addons order a folder or
     * built-in row passes a whole addon's catalogs, and catalogs stay. Answers the rows as they are now.
     */
    fun moveHomeRow(key: String, by: Int, completion: (List<HomeRowChoice>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        if (account.knownProfileId(slot) == null) error(HOME_ROWS_NOT_PAIRED)
        val collections = collectionsBySlot[slot].orEmpty()
        val arranged = arrangedHomeRows(slot, collections)
        val pins = homeRowPins()
        val row = arranged.firstOrNull { it.key == key }
        if (row != null && row.pinKey in pins) {
            val visible = pins.filter { pin -> arranged.any { it.pinKey == pin } }
            if (!editPins(slot) { SyncedHomeRowPins.withMoved(it, row.pinKey, by, visible) }) error(HOME_ROWS_NOT_PAIRED)
        } else if (row != null) {
            val fixed = arranged.filter { it.pinKey in pins }.mapTo(HashSet()) { it.key }
            HomeRowOrder.moved(arranged, key, by, fixed, layout().followAddonsOrder)?.let { moved ->
                if (!account.editHomeLayout(slot) { rows -> HomeRowOrder.withOrder(rows, moved) }) error(HOME_ROWS_NOT_PAIRED)
            }
        }
        homeRowChoices(slot, collections)
    }

    /**
     * A kids profile's approved titles, for their own row on Home (none for any other profile).
     * With "approved titles only", they are all it sees.
     */
    fun approvedTitles(): List<MetaSummary> = approvedSummaries(limits().rules)

    private fun approvedSummaries(rules: KidsRules?): List<MetaSummary> = rules?.approvedTitles.orEmpty().mapNotNull { title ->
        val id = title.ids.firstOrNull { it.startsWith("tt") } ?: title.ids.firstOrNull() ?: return@mapNotNull null
        MetaSummary(id, if (TmdbCertifications.isSeries(title.type)) "series" else "movie", title.name, title.poster ?: metahubPoster(id).takeIf { id.startsWith("tt") }, null)
    }

    /**
     * Why a kids profile can't start watching now (bedtime, or today's time used up); null when
     * it can, and always for other profiles. Checked before each title and episode plays.
     */
    fun screenTimeBlock(): ScreenTimeBlock? {
        val rules = limits().rules ?: return null
        val local = localNow()
        val minute = local.hour * 60 + local.minute
        return when (screenTime.status(currentSlot, rules, local.date.toString(), minute)) {
            is KidsScreenTimeStatus.Allowed -> null
            KidsScreenTimeStatus.Bedtime -> ScreenTimeBlock(bedtime = true)
            KidsScreenTimeStatus.DailyLimitReached -> ScreenTimeBlock(bedtime = false)
        }
    }

    /**
     * The profile whose PIN a parent enters to add screen time, as on the Android TV: the main
     * profile, when it has a PIN and isn't the one open. Null when no PIN is asked.
     */
    fun parentProfile(): ProfileSummary? =
        account.profile(DeviceProfile.PRIMARY_SLOT)?.takeIf { it.hasPin && currentSlot != it.slot }?.toSummary()

    /** A parent added [minutes] to the open profile's screen time today, and past its bedtime. */
    fun addScreenTime(minutes: Int) {
        screenTime.grant(currentSlot, minutes, today(), limits().rules?.dailyMinutes)
    }

    /** A parent lifted the open profile's screen-time limits until midnight. */
    fun liftScreenTimeForToday() {
        screenTime.unlockForDay(currentSlot, today())
    }

    /** A kids profile set to stop at the limit at once, not at the end of what is playing. */
    val screenTimeHardStop: Boolean
        get() = limits().rules?.hardStop == true

    /**
     * Whether the next episode may start on its own after [inARow] episodes did. Past the synced
     * "Are you still watching?" count, or a kids profile's cap on episodes in a row, it waits for
     * a button press (StillWatching, as the Android TV decides it). Up Next's own setting still
     * applies.
     */
    fun mayAutoplay(inARow: Int): Boolean =
        StillWatching.mayAutoplay(inARow, playerExtrasSettings(), limits().rules?.autoplayEpisodeCap)

    // --- Collections ---

    /** The collections last read for each profile slot, for their folders' tabs and titles. */
    private val collectionsBySlot = HashMap<Int, List<FetchCollection>>()

    /** Addons a collection names by address that aren't installed, read once. */
    private val collectionAddons = HashMap<String, Addon>()

    private val tmdbCollections = TmdbCollectionSources(TmdbHttpSource(http, { providerKey(FetchProviderKeys.TMDB) }))

    /**
     * The profile's collections on the Fetch website, as the Android TV shows them on Home:
     * pinned ones first. None while unpaired.
     */
    fun collections(completion: (List<CollectionSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val profileId = account.knownProfileId(slot) ?: return@run emptyList()
        val body = account.client.collections(profileId, account.profileToken(profileId))
        val list = orderCollections(CollectionsCodec.parse(body.collections))
        collectionsBySlot[slot] = list
        // A collection hidden on the profile's Home layout (here, on the Android TV or the website) stays off Home.
        val layout = account.homeLayout(slot)
        list.filter { !DeviceHomeRows.isHidden(layout, DeviceHomeRows.collectionRowKey(it.id)) }.map { it.toSummary() }
    }

    private fun folder(collectionId: String, folderId: String): Pair<FetchCollection, CollectionFolder>? {
        val collection = collectionsBySlot[currentSlot]?.firstOrNull { it.id == collectionId } ?: return null
        return collection.folders.firstOrNull { it.id == folderId }?.let { collection to it }
    }

    /** A folder's tabs, from the collections last read; none when it's gone. */
    fun folderTabs(collectionId: String, folderId: String): List<FolderTabSummary> {
        val (collection, folder) = folder(collectionId, folderId) ?: return emptyList()
        return folderTabs(collection, folder, installed.values.toList())
    }

    /**
     * A page ([page] from 1) of a folder tab's titles ([tab] a source's index, or -1 for "All":
     * each source's first page in turn, as on TV), with what the profile may not see left out.
     * TMDB sources come in [language].
     */
    fun folderPage(
        collectionId: String,
        folderId: String,
        tab: Int,
        page: Int,
        language: String,
        completion: (FolderPage?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val slot = currentSlot
        val (_, folder) = folder(collectionId, folderId) ?: error("This folder is no longer in your collections.")
        val loaded = if (tab < 0) {
            if (page > 1) return@run FolderPage(emptyList(), false)
            val pages = coroutineScope {
                folder.sources.map { source -> async { orNone { loadSource(slot, source, 1, language).items } } }.awaitAll()
            }
            SourcePage(CollectionSources.roundRobin(pages), hasMore = false)
        } else {
            val source = folder.sources.getOrNull(tab) ?: error("This folder is no longer in your collections.")
            loadSource(slot, source, page, language)
        }
        val limits = limits()
        // A title a parent approved by IMDb id stays approved when a TMDB source lists it.
        val approvedByImdb = approvedTmdbIds(limits)
        val visible = parental.filter(loaded.items, limits) { item ->
            val alias = if (item.id.startsWith("tmdb:")) approvedByImdb[approvalTypeKey(item.rawType, item.id.removePrefix("tmdb:"))] else null
            item.toRef().copy(aliases = listOfNotNull(alias))
        }
        FolderPage(shownTitles(visible, CustomPosterScreens.COLLECTIONS), loaded.hasMore)
    }

    // --- Editing collections (the Android TV's collections editor, saved to the website) ---

    /** The profile's collections for the editor, in the website's order. Needs a paired profile. */
    fun editableCollections(completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest = run(completion) {
        val (profileId, token) = collectionsOwner()
        val list = CollectionsCodec.parse(account.client.collections(profileId, token).collections)
        collectionsBySlot[currentSlot] = orderCollections(list)
        list.map { it.toEditable(installed.values.toList()) }
    }

    private fun collectionsOwner(): Pair<String, String?> {
        val profileId = account.knownProfileId(currentSlot) ?: error(COLLECTIONS_NOT_PAIRED)
        return profileId to account.profileToken(profileId)
    }

    /**
     * Applies [edit] to the collections the website holds now and saves them as its next
     * version; when another device saved meanwhile, applies it again to theirs (each edit names
     * what it changes by id, so the other device's changes stay). The editor's list after it.
     */
    private suspend fun editCollections(edit: (JsonArray) -> JsonArray): List<EditableCollection> {
        val slot = currentSlot
        val (profileId, token) = collectionsOwner()
        var attempt = 0
        while (true) {
            val current = account.client.collections(profileId, token)
            val edited = edit(current.collections)
            try {
                if (edited != current.collections) account.client.putCollections(profileId, token, edited, current.version)
            } catch (e: FetchWebsiteException) {
                if (e.isVersionConflict && ++attempt < COLLECTION_SAVE_ATTEMPTS) continue
                throw e
            }
            val list = CollectionsCodec.parse(edited)
            if (slot == currentSlot) collectionsBySlot[slot] = orderCollections(list)
            return list.map { it.toEditable(installed.values.toList()) }
        }
    }

    private fun editing(completion: (List<EditableCollection>?, String?) -> Unit, edit: (JsonArray) -> JsonArray): FetchRequest =
        run(completion) { editCollections(edit) }

    fun addCollection(title: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest {
        val id = newCollectionId()
        return editing(completion) { CollectionEdits.addCollection(it, id, title.ifBlank { "Collection" }) }
    }

    fun renameCollection(id: String, title: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { if (title.isBlank()) it else CollectionEdits.renameCollection(it, id, title) }

    fun pinCollection(id: String, pinned: Boolean, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.setPinned(it, id, pinned) }

    /** Moves a collection [by] places: -1 up, 1 down. */
    fun moveCollection(id: String, by: Int, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.moveCollection(it, id, by) }

    fun deleteCollection(id: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.deleteCollection(it, id) }

    fun addFolder(collectionId: String, title: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest {
        val folder = CollectionFolder(id = newCollectionId(), title = title.ifBlank { "Folder" }.trim(), tileShape = PosterShape.POSTER)
        return editing(completion) { CollectionEdits.addFolder(it, collectionId, folder) }
    }

    // Each folder field is saved on its own, so changing one doesn't undo another device's
    // change to another.

    fun renameFolder(collectionId: String, folderId: String, title: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { if (title.isBlank()) it else CollectionEdits.editFolder(it, collectionId, folderId, title = title) }

    /** The folder's emoji; empty for none. */
    fun setFolderEmoji(collectionId: String, folderId: String, emoji: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.editFolder(it, collectionId, folderId, emoji = emoji) }

    /** The folder's tile [shape]: "poster", "landscape" or "square". */
    fun setFolderShape(collectionId: String, folderId: String, shape: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.editFolder(it, collectionId, folderId, shape = tileShapeOf(shape)) }

    fun setFolderHideTitle(collectionId: String, folderId: String, hideTitle: Boolean, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.editFolder(it, collectionId, folderId, hideTitle = hideTitle) }

    fun moveFolder(collectionId: String, folderId: String, by: Int, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.moveFolder(it, collectionId, folderId, by) }

    fun deleteFolder(collectionId: String, folderId: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.deleteFolder(it, collectionId, folderId) }

    /** Removes the source [EditableSource.key] names, wherever another device has moved it. */
    fun removeSource(collectionId: String, folderId: String, key: String, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.removeSource(it, collectionId, folderId, key) }

    fun moveSource(collectionId: String, folderId: String, key: String, by: Int, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest =
        editing(completion) { CollectionEdits.moveSource(it, collectionId, folderId, key, by) }

    /** The installed addons' catalogs a folder can list, without the search-only ones. */
    fun catalogChoices(): List<CatalogChoice> = installed.values.flatMap { addon ->
        addon.catalogs.filter { !it.requiresExtra("search") && it.requiredBrowseExtraArgs() != null }.map { catalog ->
            CatalogChoice(addon.id, addon.displayName, catalog.rawType, catalog.id,
                catalog.name.ifBlank { catalog.id }.replaceFirstChar { it.uppercase() }, catalogTypeLabel(catalog.rawType) ?: catalog.rawType)
        }
    }

    fun addCatalogSource(collectionId: String, folderId: String, choice: CatalogChoice, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest {
        // Kept with the addon's address too, so another device without it installed can still read it.
        val source = AddonCatalogCollectionSource(choice.addonId, choice.type, choice.catalogId, addonUrl = installedUrls[choice.addonId])
        return editing(completion) { CollectionEdits.addSource(it, collectionId, folderId, source) }
    }

    /** TMDB's movie collections, companies or people ([kind]: "collection", "company", "person") named like [query]. */
    fun searchTmdbSources(kind: String, query: String, completion: (List<TmdbSourceHit>?, String?) -> Unit): FetchRequest = run(completion) {
        val language = tmdbSettings().language
        if (providerKey(FetchProviderKeys.TMDB).isNullOrBlank()) error("Add a TMDB API key in Settings › TMDB to use TMDB sources.")
        val hits = when (kind) {
            "collection" -> tmdbCollections.searchCollections(query, language)
            "company" -> tmdbCollections.searchCompanies(query)
            "person" -> tmdbCollections.searchPeople(query, language)
            else -> emptyList()
        }
        hits.map { TmdbSourceHit(kind, it.id, it.name, it.subtitle, it.image) }
    }

    fun addTmdbSource(collectionId: String, folderId: String, hit: TmdbSourceHit, completion: (List<EditableCollection>?, String?) -> Unit): FetchRequest {
        val source = when (hit.kind) {
            "collection" -> TmdbCollectionSource(TmdbCollectionSourceType.COLLECTION, hit.name, hit.id, sortBy = TmdbCollectionSort.ORIGINAL.value)
            "company" -> TmdbCollectionSource(TmdbCollectionSourceType.COMPANY, hit.name, hit.id)
            else -> TmdbCollectionSource(TmdbCollectionSourceType.PERSON, hit.name, hit.id)
        }
        return editing(completion) { CollectionEdits.addSource(it, collectionId, folderId, source) }
    }

    private fun newCollectionId(): String = "${Clock.System.now().toEpochMilliseconds()}-${Random.nextInt(0, Int.MAX_VALUE).toString(36)}"

    /** Whether [url] is an addon the profile has but switched off on the website. */
    private fun isDisabledAddon(slot: Int, url: String?): Boolean {
        val key = url?.let(::addonAddress) ?: return false
        return account.addons(slot).any { !it.enabled && addonAddress(it.manifestUrl) == key }
    }

    /**
     * The extras a folder's catalog is read with: those the catalog requires (with their
     * defaults, as Home reads it), and the source's own genre over them.
     */
    private fun sourceExtra(catalog: CatalogDescriptor, source: AddonCatalogCollectionSource): Map<String, String> {
        val genre = CollectionSources.genreExtra(source)
        val required = catalog.requiredBrowseExtraArgs().orEmpty().filterKeys { key -> genre.keys.none { it.equals(key, ignoreCase = true) } }
        return required + genre
    }

    /** One page of a folder source, read as the desktop's `CollectionSourceResolver` reads it. */
    private suspend fun loadSource(slot: Int, source: CollectionSource, page: Int, language: String): SourcePage = when (source) {
        is AddonCatalogCollectionSource -> {
            val found = CollectionSources.findCatalog(installed.values.toList(), source)
            // An addon switched off for the profile isn't read, by its saved address either.
            if (found == null && isDisabledAddon(slot, source.addonUrl)) return SourcePage(emptyList(), false)
            val (addon, catalog) = found ?: run {
                val url = source.addonUrl ?: error(COLLECTION_ADDON_MISSING)
                val remote = collectionAddons[url] ?: addons.fetchAddon(url).also { collectionAddons[url] = it }
                CollectionSources.findCatalog(listOf(remote), source) ?: error("The addon no longer has this catalog.")
            }
            val canPage = catalog.supportsExtra("skip")
            if (page > 1 && !canPage) {
                SourcePage(emptyList(), false)
            } else {
                val items = addons.catalog(addon, catalog, skip = (page - 1) * catalog.skipStep(), extra = sourceExtra(catalog, source))
                SourcePage(items, hasMore = canPage && items.isNotEmpty())
            }
        }
        is TmdbCollectionSource -> tmdbCollections.resolve(source, page, language)
        is TraktCollectionSource -> {
            check(trakt.available) { "This build has no Trakt client id" }
            val series = source.mediaType == TmdbCollectionMediaType.TV
            val read: suspend (TrackingTokens?) -> TraktListPage = { tokens ->
                trakt.client.publicListItems(
                    tokens, source.traktListId.toString(), if (series) "show" else "movie", page, CollectionSources.TRAKT_PAGE_LIMIT,
                    TraktListSort.normalize(source.sortBy), TraktSortHow.normalize(source.sortHow)
                )
            }
            // A private list of the profile's own needs its sign-in; a public one doesn't.
            val result = trakt.withTokens(slot) { read(it) } ?: read(null)
            val items = CollectionSources.traktPreviews(result, series)
            SourcePage(items, hasMore = page < result.pageCount && items.isNotEmpty())
        }
        is FetchListCollectionSource -> {
            if (page > 1) {
                SourcePage(emptyList(), false)
            } else {
                val profileId = account.knownProfileId(slot) ?: error("Pair with your Fetch website to see its lists")
                val types = when (source.mediaType) {
                    TmdbCollectionMediaType.MOVIE -> listOf("movie")
                    TmdbCollectionMediaType.TV -> listOf("series")
                    null -> listOf("movie", "series")
                }
                val token = account.profileToken(profileId)
                val items = types.flatMap { account.client.listMetas(profileId, source.listId, it, token) }
                SourcePage(items.distinctBy { "${it.apiType}:${it.id}" }, hasMore = false)
            }
        }
        is LocalListCollectionSource -> error("This list is kept on another device.")
    }

    // --- Stats ---

    /**
     * The profile's watch statistics (totals, streaks, badges, the last twelve months, genres,
     * top-rated titles), as the Android TV's Stats shows them. From the Fetch website for a
     * profile it has, top-rated titles the profile may not see left out; for any other, worked out
     * here from the profile's watch history ([localStatsHistory]), as the Android TV's
     * `LocalStatsSource` does.
     */
    fun stats(completion: (StatsSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val profileId = account.knownProfileId(currentSlot)
        if (profileId == null) {
            val history = localStatsHistory(fresh = true)
            return@run statsSummary(
                LocalWatchStats.totals(history, now()),
                LocalWatchStats.detailed(history, localNow().date, TimeZone.currentSystemDefault()),
                localNow().date.year,
                allowed = { true },
                fromWebsite = false,
                detailsPartial = history.detailsPartial,
                datesPartial = history.datesPartial
            )
        }
        val token = account.profileToken(profileId)
        val (totals, detailed) = coroutineScope {
            val totals = async { account.client.watchStats(profileId, token) }
            val detailed = async { account.client.detailedStats(profileId, token) }
            totals.await() to detailed.await()
        }
        val allowed = statsAllowed(detailed.topRated)
        statsSummary(totals, detailed, localNow().date.year, { it.imdbId in allowed })
    }

    /** The profile's year in review for [year]: from the Fetch website, or worked out here as [stats] is. */
    fun yearInReview(year: Int, completion: (YearReviewSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val profileId = account.knownProfileId(currentSlot)
        if (profileId == null) {
            val history = localStatsHistory(fresh = false)
            return@run yearReviewSummary(LocalWatchStats.yearInReview(history, year, TimeZone.currentSystemDefault())) { true }
        }
        val review = account.client.yearInReview(profileId, account.profileToken(profileId), year)
        val allowed = statsAllowed(review.topRated)
        yearReviewSummary(review) { it.imdbId in allowed }
    }

    /** Whether [stats] reads the Fetch website (a profile it has) rather than working them out here. */
    val statsFromWebsite: Boolean get() = account.knownProfileId(currentSlot) != null

    /** The history [stats] last worked from, by profile slot, so a year in review needn't read it again. */
    private var statsHistory: Pair<Int, LocalWatchHistory>? = null

    /**
     * The open profile's watch history, for stats worked out here: read from the tracker it
     * follows (its watch progress source when that is Trakt, Simkl or MDBList and connected, else
     * the first of them connected), Trakt's with each title's genres, runtime and rating; with
     * none, what this Apple TV keeps ([LocalWatchHistories.fromProgress]). Titles still without
     * genres are looked up on TMDB when there is a key, the most recently watched first. Read
     * again when [fresh]; otherwise the last read for this profile is kept.
     */
    private suspend fun localStatsHistory(fresh: Boolean): LocalWatchHistory {
        val slot = currentSlot
        if (!fresh) statsHistory?.takeIf { it.first == slot }?.let { return it.second }
        val connected = syncs.map { it.link }.filter { it.account(slot) != null }
        val chosen = effectiveProgressSource(trackingOptions().watchProgressSource, connected.mapTo(mutableSetOf()) { it.source })
        val link = connected.firstOrNull { it.source == chosen } ?: connected.firstOrNull()
        val read = when {
            link == null -> LocalWatchHistories.fromProgress(progress)
            link === trakt -> trakt.withTokens(slot) { trakt.client.watchedHistory(it) }
            else -> link.withTokens(slot) { LocalWatchHistories.fromRemote(link.watched(it)) }
        } ?: error(STATS_HISTORY_UNREADABLE)
        val history = withStatsDetails(read)
        // Another profile opened meanwhile: this is the last one's, and not kept.
        if (slot == currentSlot) statsHistory = slot to history
        return history
    }

    /** [history] with TMDB's genres, runtime, rating and poster for its titles that have none, when there is a TMDB key. */
    private suspend fun withStatsDetails(history: LocalWatchHistory): LocalWatchHistory {
        if (!tmdbMetadata.isConfigured) return history
        val wanted = LocalWatchStats.titlesToLookUp(history)
        if (wanted.isEmpty()) return history
        val language = tmdbSettings().language.ifBlank { "en" }
        val permits = Semaphore(STATS_LOOKUPS_AT_ONCE)
        val found = coroutineScope {
            wanted.map { title ->
                async {
                    permits.withPermit {
                        tmdbOrNull {
                            val series = title.type != "movie"
                            val tmdbId = tmdbMetadata.tmdbId(title.id, series) ?: return@tmdbOrNull null
                            val details = tmdbMetadata.title(tmdbId, series, language) ?: return@tmdbOrNull null
                            LocalTitle(title.id, title.type, details.title ?: title.name, details.poster, details.genres, details.runtimeMinutes, details.rating)
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return LocalWatchStats.withDetails(history, found)
    }

    private suspend fun statsAllowed(titles: List<WebsiteRatedTitle>): Set<String> =
        parental.filter(titles, limits()) { TitleRef(it.imdbId, if (it.type == "movie") "movie" else "series") }.map { it.imdbId }.toSet()

    // --- Import from another source ---

    private fun importPlace(id: String): ImportPlace = ImportPlace(
        id,
        when (id) {
            ImportPlaces.FETCH -> WatchProgressSourceOption.FETCH_WEBSITE.label
            ImportPlaces.DEVICE -> ImportPlaces.DEVICE_NAME
            else -> WatchProgressSourceOption.entries.firstOrNull { it.key == id }?.label ?: id
        }
    )

    /**
     * Where the open profile can import watch history from, and into, now: into its source of
     * truth (the watch progress source it uses while that is connected, else this Apple TV),
     * from every other place it has. As the Android TV's `TrackingImportService.importSources`.
     */
    fun importChoices(): ImportChoices {
        val available = progressSources()
        val source = effectiveProgressSource(trackingOptions().watchProgressSource, available)
        val target = if (source in available) source.key.let { if (source == WatchProgressSourceOption.FETCH_WEBSITE) ImportPlaces.FETCH else it } else ImportPlaces.DEVICE
        val places = buildList {
            if (WatchProgressSourceOption.FETCH_WEBSITE in available) add(ImportPlaces.FETCH)
            for (option in listOf(WatchProgressSourceOption.TRAKT, WatchProgressSourceOption.SIMKL, WatchProgressSourceOption.MDBLIST)) {
                if (option in available) add(option.key)
            }
            add(ImportPlaces.DEVICE)
        }
        return ImportChoices(importPlace(target), places.filter { it != target }.map(::importPlace))
    }

    /**
     * Copies [source]'s watch history into the profile's source of truth ([importChoices]), as
     * the Android TV's import does (shared [planTrackingImport]): every title watched there is
     * marked watched (marks are only added), and every resume point is copied unless the target
     * has something at least as recent for it. Written one at a time, for the profile open when
     * it began: another profile opening stops the rest ([ImportSummary.profileChanged]).
     */
    fun importHistory(source: String, completion: (ImportSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val generation = profileGeneration
        val choices = importChoices()
        val from = choices.sources.firstOrNull { it.id == source } ?: error("That source isn't connected")
        writeImport(slot, generation, from, choices.target, importSnapshot(slot, from.id))
    }

    /**
     * Writes [source] (read from [from]) into [into], the profile's source of truth, by the
     * rules [importHistory] describes; the profile is the one in [slot] when the import began
     * ([generation]).
     */
    private suspend fun writeImport(
        slot: Int,
        generation: Int,
        from: ImportPlace,
        into: ImportPlace,
        source: TrackingImportSnapshot
    ): ImportSummary {
        val plan = planTrackingImport(source, importSnapshot(slot, into.id))
        var changed = false
        fun still(): Boolean {
            if (generation != profileGeneration) changed = true
            return !changed
        }
        if (!still()) error("Another profile was opened while this was imported")
        var watchedDone = 0
        var progressDone = 0
        var failed = 0
        when (into.id) {
            ImportPlaces.DEVICE -> {
                val (after, marked, resumed) = TrackingImportSnapshots.intoProgress(progress, plan.watched, plan.progress)
                update(after)
                watchedDone = marked
                progressDone = resumed
                failed = plan.watched.size + plan.progress.size - marked - resumed
            }
            ImportPlaces.FETCH -> {
                val active = tracker
                for (item in plan.watched) {
                    if (!still()) break
                    val target = importPlaybackTarget(item.contentId, item.contentType, item.title, item.poster, item.season, item.episode)
                    val sent = target != null && quietlyTrue {
                        active.setWatched(target, true, item.watchedAt.takeIf { it > 0 }, dateUnknown = item.watchedAt <= 0)
                    }
                    if (sent) watchedDone++ else failed++
                }
                for (point in plan.progress) {
                    if (!still()) break
                    val target = importPlaybackTarget(point.contentId, point.contentType, point.name, point.poster, point.season, point.episode)
                    // Counted only when the website took it: one that fails isn't kept to send
                    // again, so it is lost, and the summary says it failed.
                    val sent = target != null && quietlyTrue { active.importPosition(target, point) }
                    if (sent) progressDone++ else failed++
                }
                quietlyTrue { active.refresh(force = true); true }
            }
            else -> {
                val sync = syncs.firstOrNull { it.link.source.key == into.id } ?: error("That service isn't connected")
                val link = sync.link
                for (item in plan.watched) {
                    if (!still()) break
                    val tracked = TrackingImportSnapshots.trackedItem(item)
                    val sent = tracked != null && quietlyTrue {
                        link.withTokens(slot) { tokens ->
                            if (item.watchedAt > 0) link.recordPlay(tokens, tracked, item.watchedAt) else link.setHistory(tokens, tracked, true)
                        } != null
                    }
                    if (sent) watchedDone++ else failed++
                }
                for (point in plan.progress) {
                    if (!still()) break
                    val tracked = TrackingImportSnapshots.trackedItem(point)
                    val sent = tracked != null && quietlyTrue {
                        link.withTokens(slot) { tokens -> link.scrobble(tokens, ScrobbleAction.PAUSE, tracked, point.progressPercentage * 100f) } != null
                    }
                    if (sent) progressDone++ else failed++
                }
                // Read again at the next refresh, with what was written.
                sync.pulledAt = 0L
            }
        }
        return ImportSummary(
            source = from,
            target = into,
            watchedImported = watchedDone,
            watchedSkipped = plan.watchedSkipped,
            progressImported = progressDone,
            progressSkipped = plan.progressSkipped,
            failed = if (changed) failed + (plan.watched.size + plan.progress.size - watchedDone - progressDone - failed) else failed,
            profileChanged = changed,
            unreadable = source.unreadable
        )
    }

    private val stremio = StremioAccountClient(http)
    private val stremioImporter = StremioImporter(stremio, now)

    /**
     * A Stremio link code for [importFromStremio], and the page on stremio.com where a phone
     * approves it, as the Android TV's Stremio import begins.
     */
    fun stremioLinkCode(completion: (StremioCodeSummary?, String?) -> Unit): FetchRequest = run(completion) {
        stremio.createLinkCode().let { StremioCodeSummary(it.code, it.link) }
    }

    /**
     * Imports a Stremio account's library into the profile's source of truth, as the Android
     * TV's `startStremioLink` does: waits for [code] to be approved (every
     * [StremioAccountClient.LINK_POLL_MS], for up to [StremioAccountClient.LINK_TIMEOUT_MS]),
     * reads the library once, fetches each series' episodes from the addons to place its watched
     * episodes (shared [StremioImporter]), writes it as [importHistory] does, then signs the
     * session out again. Fails with [STREMIO_EXPIRED], [STREMIO_NETWORK] or
     * [STREMIO_PROFILE_CHANGED] (the Android TV's three reasons) before anything is written.
     */
    fun importFromStremio(code: String, completion: (ImportSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val slot = currentSlot
        val generation = profileGeneration
        val authKey = try {
            stremioImporter.awaitApproval(code)
        } catch (e: StremioLinkException) {
            error(if (e.reason == StremioLinkException.Reason.NETWORK) STREMIO_NETWORK else STREMIO_EXPIRED)
        }
        var signedOut = false
        val summary = try {
            // The import lands in the profile that asked for it, not whichever is open at approval.
            if (generation != profileGeneration) error(STREMIO_PROFILE_CHANGED)
            val snapshot = stremioImporter.read(authKey) { id -> addons.meta(installed.values.toList(), "series", id)?.videos }
            writeImport(slot, generation, ImportPlace(ImportPlaces.STREMIO, ImportPlaces.STREMIO_NAME), importChoices().target, snapshot)
        } finally {
            // Refused or not reached: the import stands, and its summary says so.
            signedOut = stremioImporter.signOut(authKey)
        }
        if (signedOut) summary else summary.withSignOutUnconfirmed()
    }

    /** What [place] holds for the profile in [slot] now, read fresh. */
    private suspend fun importSnapshot(slot: Int, place: String): TrackingImportSnapshot = when (place) {
        ImportPlaces.DEVICE -> TrackingImportSnapshots.fromProgress(progress)
        ImportPlaces.FETCH -> {
            // One held from before may lack what another device has marked since. A write landing
            // meanwhile turns the first read away.
            if (!tracker.refresh(force = true) && !tracker.refresh(force = true)) error("The Fetch website couldn't be read")
            val snapshot = tracker.snapshot ?: error("The Fetch website couldn't be read")
            if (snapshot.locked) error("Enter the profile's PIN to read its history on the Fetch website")
            TrackingImportSnapshots.fromWebsite(snapshot)
        }
        else -> {
            val link = syncs.map { it.link }.firstOrNull { it.source.key == place } ?: error("That service isn't connected")
            link.withTokens(slot) { tokens -> TrackingImportSnapshots.fromRemote(link.playback(tokens), link.watched(tokens), place) }
                ?: error("${importPlace(place).name} isn't connected")
        }
    }

    /** [block]'s answer, false for any failure but a cancellation. */
    private suspend fun quietlyTrue(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    // --- Calendar ---

    /**
     * The calendar the Android TV shows: upcoming episodes of the series this profile follows,
     * [days] days ahead, and the past week's for what aired recently and whether it was watched,
     * from the Fetch website as it builds them. Grouped by local day ([groupCalendar]); what the
     * profile may not see is left out.
     */
    fun calendar(days: Int, completion: (List<CalendarDaySummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val profileId = account.knownProfileId(currentSlot) ?: return@run localCalendar(days)
        val token = account.profileToken(profileId)
        val today = localNow().date
        val upcoming = account.client.calendar(profileId, token, days)
        // Extra: if the past week can't be read, the days ahead still show.
        val recent = orNone {
            account.client.calendar(profileId, token, CALENDAR_PAST_DAYS, today.minus(CALENDAR_PAST_DAYS, DateTimeUnit.DAY).toString())
        }
        val entries = parental.filter(recent + upcoming, limits()) { TitleRef(it.seriesImdbId, if (it.isMovie) "movie" else "series") }
        groupCalendar(entries, today, TimeZone.currentSystemDefault())
    }

    /**
     * Marks a calendar entry watched, or not, as its detail page would: the same trackers hear
     * of it. False when no addon lists the episode.
     */
    fun setCalendarWatched(
        seriesId: String,
        isMovie: Boolean,
        season: Int,
        episode: Int,
        watched: Boolean,
        completion: (Boolean?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val meta = metas[seriesId] ?: loadMeta(if (isMovie) "movie" else "series", seriesId)
        val videoIds = if (isMovie) {
            emptyList()
        } else {
            listOf(meta.videos.firstOrNull { it.season == season && it.episode == episode }?.id ?: return@run false)
        }
        setWatched(meta.id, videoIds, watched) != null
    }

    /** The profile's TMDB key (the website's, or the one typed here while unpaired), else this build's ([buildTmdbKey]). */
    private fun calendarTmdbKey(): String? = providerKey(FetchProviderKeys.TMDB)?.takeIf { it.isNotBlank() }
        ?: buildTmdbKey.trim().takeIf { it.isNotEmpty() }

    /**
     * This build's TMDB key (`TMDB_API_KEY` when it was built, as the Android TV's
     * `BuildConfig.TMDB_API_KEY`), for what a profile without the Fetch website works out from
     * TMDB itself: its calendar. Blank: no such calendar.
     */
    var buildTmdbKey: String = ""

    private val localCalendarTmdb = TmdbCalendar(http, ::calendarTmdbKey)
    private val localCalendarPeople = TmdbPeople(http, ::calendarTmdbKey)

    /** TMDB's answers for the calendar, by show and language, for an hour: reopening it doesn't ask again. */
    private val localCalendarShows = HashMap<String, Pair<Long, com.fetch.tv.data.calendar.TmdbCalendarShow?>>()

    /**
     * The calendar of a profile the Fetch website doesn't have, worked out here as the Android
     * TV's `WatchHistoryCalendarSource` does: the [LocalCalendar.SERIES_LIMIT] series it watched
     * most recently on this Apple TV, each one's episode of the past week and next episode from
     * TMDB. Needs a TMDB key; fails when TMDB answered for none of them.
     */
    private suspend fun localCalendar(days: Int): List<CalendarDaySummary> {
        if (!localCalendarTmdb.isConfigured) error(CALENDAR_NOT_PAIRED)
        val series = LocalCalendar.startedSeries(progress)
        if (series.isEmpty()) return emptyList()
        val today = localNow().date
        // A profile without the website has the TMDB settings' defaults: TMDB's English.
        val language = "en"
        val semaphore = Semaphore(CALENDAR_LOOKUPS)
        val looked = coroutineScope {
            series.map { show ->
                async {
                    semaphore.withPermit {
                        show to try {
                            Result.success(localCalendarShow(show.id, language))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }
                }
            }.awaitAll()
        }
        if (looked.none { it.second.isSuccess }) {
            throw looked.firstNotNullOfOrNull { it.second.exceptionOrNull() } ?: IllegalStateException("TMDB didn't answer")
        }
        val watched = LocalCalendar.watchedEpisodeKeys(progress)
        val hideStills = layout().blurUnwatchedEpisodes
        val entries = looked.flatMap { (show, result) ->
            val details = result.getOrNull() ?: return@flatMap emptyList()
            LocalCalendar.entries(show, details, today, days, watched, hideStills)
        }
        val allowed = parental.filter(entries, limits()) { TitleRef(it.seriesImdbId, "series") }
        return groupCalendar(allowed, today, TimeZone.currentSystemDefault())
    }

    private suspend fun localCalendarShow(id: String, language: String): com.fetch.tv.data.calendar.TmdbCalendarShow? {
        val key = "$id:$language"
        localCalendarShows[key]?.takeIf { now() - it.first in 0 until CALENDAR_CACHE_MS }?.let { return it.second }
        // By the key the calendar has, which may be the build's alone (the cast pages' needs the website's).
        val tmdbId = if (id.startsWith("tmdb:")) id.removePrefix("tmdb:").toIntOrNull() else localCalendarPeople.tmdbId(id, "series")
        val show = localCalendarTmdb.show(tmdbId ?: return null, language)
        // Only an answer is kept: a show TMDB doesn't have is asked about again next time.
        if (show != null) localCalendarShows[key] = now() to show
        return show
    }

    private fun localNow() = Instant.fromEpochMilliseconds(now()).toLocalDateTime(TimeZone.currentSystemDefault())

    private fun today(): String = localNow().date.toString()

    // --- Because you watched ---

    private val suggestions = TmdbBecauseYouWatched(http, { providerKey(FetchProviderKeys.TMDB) })

    /** Complete rows already built, by seed, type and language: TMDB is asked once for each. */
    private val suggestionCache = HashMap<String, List<TmdbSuggestion>>()

    /**
     * Home's "Because you watched" rows, as the Android TV's: one for each of the last
     * [SUGGESTION_ROWS] titles the profile finished, from TMDB's recommendations with a reason
     * each. Only with the profile's TMDB key and its synced TMDB settings on (TMDB, and its More
     * like this); titles already in Continue Watching and ones the profile may not see are left
     * out. Fails quietly: no rows.
     */
    fun becauseYouWatched(completion: (List<SuggestionRow>?, String?) -> Unit): FetchRequest = run(completion) {
        val settings = syncedJson()?.let { SyncedTmdbSuggestions.of(it) } ?: SyncedTmdbSuggestions()
        if (!settings.enabled || !suggestions.isConfigured) return@run emptyList()
        val generation = profileGeneration
        val limits = limits()
        // A title the profile may no longer see isn't a seed: its name would head the row.
        val finished = progress.finished.filter { it.name.isNotBlank() }.distinctBy { it.contentId.lowercase() }
        val seeds = parental.filter(finished, limits) { TitleRef(it.contentId, it.contentType) }.take(SUGGESTION_ROWS)
        val language = TmdbTrailers.normalizeLanguage(settings.language)
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
        val rows = coroutineScope {
            seeds.map { seed ->
                async {
                    val type = if (TmdbCertifications.isSeries(seed.contentType)) "series" else "movie"
                    val tmdbId = tmdbIdOf(seed.contentId, type) ?: return@async null
                    val key = "$type:$tmdbId:$language"
                    val items = suggestionCache[key] ?: suggestions.suggestions(tmdbId, type, language, today, minItems = 1)?.also {
                        if (it.complete && generation == profileGeneration) suggestionCache[key] = it.items
                    }?.items ?: return@async null
                    seed to items
                }
            }.awaitAll().filterNotNull()
        }
        if (generation != profileGeneration || rows.isEmpty()) return@run emptyList()
        // A title a parent approved by IMDb id stays approved when TMDB suggests it.
        val approvedByImdb = approvedTmdbIds(limits)
        // Titles in Continue Watching are one press away there (the Android TV's #815).
        val watching = continueWatching().mapNotNull { item ->
            val type = if (TmdbCertifications.isSeries(item.contentType)) "series" else "movie"
            tmdbIdOf(item.contentId, type)?.let { approvalTypeKey(type, it.toString()) }
        }.toSet()
        rows.mapNotNull { (seed, items) ->
            val kept = items.filter { approvalTypeKey(it.type, it.id.toString()) !in watching }
            val metas = kept.map { MetaSummary("tmdb:${it.id}", it.type, it.title, it.poster, it.year?.toString()) }
            val allowed = parental.filter(metas, limits) { meta ->
                TitleRef(meta.id, meta.type, aliases = listOfNotNull(approvedByImdb[approvalTypeKey(meta.type, meta.id.removePrefix("tmdb:"))]))
            }.map { it.id }.toSet()
            val shown = kept.zip(metas).filter { it.second.id in allowed }.map { (suggestion, meta) ->
                val (kind, name) = reasonOf(suggestion.reason)
                SuggestedTitle(meta, kind, name)
            }
            // As few as Home would show after these filters makes no row, as before them.
            if (shown.size < TmdbBecauseYouWatched.MIN_ITEMS) null else SuggestionRow(seed.contentId, seed.name, shown)
        }
    }

    // --- After a movie: the recommendation card ---

    /**
     * What to watch next, for the card that ends [contentId] (a movie, or a show's last aired
     * episode), as on the Android TV: from the profile's More like this source, as the title
     * page asks it ([moreLikeThisSource]): Trakt's or Simkl's related titles, or TMDB's
     * recommendations (the same lookup "Because you watched" makes, with its reasons).
     * Up to [PostPlayRules.MAX_RECOMMENDATIONS] the profile may see and hasn't watched or put
     * aside as Not interested, each with its addon's artwork and plot; empty when there's none.
     */
    fun postPlay(contentId: String, completion: (List<PostPlaySummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = metas[contentId] ?: return@run emptyList()
        val type = if (meta.rawType == "movie") "movie" else "series"
        val generation = profileGeneration
        val limits = limits()
        val imdb = (meta.imdbId ?: contentId).takeIf { it.startsWith("tt") }
        var tmdbId: Int? = null
        // The seed's TMDB id is looked up inside the budget, and only when TMDB is asked at all.
        val candidates = withTimeoutOrNull(POST_PLAY_LOOKUP_MS) {
            when (moreLikeThisSource()) {
                MoreLikeThisChoice.Source.TRAKT -> traktPostPlay(imdb, type)
                MoreLikeThisChoice.Source.SIMKL -> simklRelatedOf(imdb).map { PostPlayCandidate(it, null, null, null, null) }
                MoreLikeThisChoice.Source.TMDB -> tmdbPostPlay(imdb ?: contentId, type) { tmdbId = it }.orEmpty()
                MoreLikeThisChoice.Source.NONE -> emptyList()
            }
        }.orEmpty()
        val seedTmdb = tmdbId ?: contentId.removePrefix("tmdb:").takeIf { contentId.startsWith("tmdb:") }?.toIntOrNull()
        val excluded = setOfNotNull("$type:$contentId", "$type:${meta.id}", imdb?.let { "$type:$it" }, seedTmdb?.let { "$type:tmdb:$it" })
        if (generation != profileGeneration) return@run emptyList()
        val approvedByImdb = approvedTmdbIds(limits)
        val allowed = parental.filter(candidates.map { it.meta }, limits) { m ->
            TitleRef(m.id, m.type, aliases = listOfNotNull(approvedByImdb[approvalTypeKey(m.type, m.id.removePrefix("tmdb:"))]))
        }.map { it.id }.toSet()
        val visible = visibleSuggestions(candidates.map { it.meta }).map { it.id }.toSet()
        val pool = candidates
            .filter { it.meta.id in allowed && it.meta.id in visible && !isWatched(progress, it.meta.id, it.meta.type) }
            .filter { "${it.meta.type}:${it.meta.id}".lowercase() !in excluded.map(String::lowercase) }
            .distinctBy { "${it.meta.type}:${it.meta.id}".lowercase() }
            .take(POST_PLAY_POOL)
        // Each from its addon: the artwork, plot and id the title's page and sources use.
        val resolved = coroutineScope {
            pool.map { candidate -> async { postPlaySummary(candidate) } }.awaitAll().filterNotNull()
        }
        if (generation != profileGeneration) return@run emptyList()
        // Watched or Not interested under any of the title's ids: the addon's, TMDB's or IMDb's.
        val unwatched = resolved.filter { found ->
            val ids = found.aliases.map { MetaSummary(it, found.summary.type, found.summary.name, null, null) }
            ids.none { isWatched(progress, it.id, it.type) } && visibleSuggestions(ids).size == ids.size &&
                ids.none { "${it.type}:${it.id}".lowercase() in excluded.map(String::lowercase) }
        }.map { it.summary }
        PostPlayRules.choose(unwatched, { "${it.type}:${it.id}" }, excluded) { it.backdrop != null }
    }

    /** A title for the card, and every id it is known by. */
    private class PostPlayFound(val summary: PostPlaySummary, val aliases: List<String>)

    /** A title the card may offer, before its addon fills it in. */
    private class PostPlayCandidate(val meta: MetaSummary, val backdrop: String?, val overview: String?, val reasonKind: String?, val reasonName: String?)

    private suspend fun tmdbPostPlay(seed: String, type: String, seedTmdb: (Int?) -> Unit): List<PostPlayCandidate>? {
        val settings = syncedJson()?.let { SyncedTmdbSuggestions.of(it) } ?: SyncedTmdbSuggestions()
        if (!settings.enabled || !suggestions.isConfigured) return null
        val tmdbId = tmdbIdOf(seed, type).also(seedTmdb) ?: return null
        val language = TmdbTrailers.normalizeLanguage(settings.language)
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
        val key = "$type:$tmdbId:$language"
        val generation = profileGeneration
        val items = suggestionCache[key] ?: suggestions.suggestions(tmdbId, type, language, today, minItems = 1)?.also {
            if (it.complete && generation == profileGeneration) suggestionCache[key] = it.items
        }?.items ?: return null
        return items.map { item ->
            val (kind, name) = reasonOf(item.reason)
            PostPlayCandidate(MetaSummary("tmdb:${item.id}", item.type, item.title, item.poster, item.year?.toString()), item.backdrop, item.overview, kind, name)
        }.takeIf { it.isNotEmpty() }
    }

    private suspend fun traktPostPlay(imdb: String?, type: String): List<PostPlayCandidate> {
        if (imdb == null || !trakt.available) return emptyList()
        return trakt.client.related(null, imdb, isShow = type != "movie")
            .filter { it.id.startsWith("tt") }
            .map { PostPlayCandidate(MetaSummary(it.id, if (it.isShow) "series" else "movie", it.title, it.poster ?: metahubPoster(it.id), it.year?.toString()), null, null, null, null) }
    }

    /** [candidate] with its addon's details; as TMDB or Trakt gave it when no addon answers in time, none when the profile may not see it. */
    private suspend fun postPlaySummary(candidate: PostPlayCandidate): PostPlayFound? {
        val c = candidate.meta
        val meta = try {
            withTimeoutOrNull(POST_PLAY_META_MS) { loadMeta(c.type, c.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.message == NOT_ON_PROFILE) return null
            null
        }
        // A TMDB title no addon answered for is still checked against its IMDb id.
        val imdbAlias = meta?.imdbId?.takeIf { it.startsWith("tt") }
            ?: if (meta?.id?.startsWith("tt") == true) null else imdbOfTmdb(c.id, c.type)
        val summary = PostPlaySummary(
            id = meta?.id ?: c.id,
            type = c.type,
            name = meta?.name?.takeIf { it.isNotBlank() } ?: c.name,
            poster = meta?.poster ?: c.poster,
            backdrop = meta?.background ?: candidate.backdrop,
            logo = meta?.logo,
            overview = meta?.description?.takeIf { it.isNotBlank() } ?: candidate.overview,
            releaseInfo = meta?.releaseInfo ?: c.releaseInfo,
            runtime = meta?.runtime,
            genres = meta?.genres.orEmpty().take(3),
            imdbRating = meta?.imdbRating?.let { com.fetch.tv.core.util.formatFixed(it.toDouble(), 1) },
            reasonKind = candidate.reasonKind,
            reasonName = candidate.reasonName,
            imdbId = imdbAlias ?: (meta?.id ?: c.id).takeIf { it.startsWith("tt") },
        )
        return PostPlayFound(summary, listOfNotNull(summary.id, c.id, imdbAlias).distinct())
    }

    /** IMDb's id for a `tmdb:` [id], in time for the card; null for any other id, or none in time. */
    private suspend fun imdbOfTmdb(id: String, type: String): String? {
        val tmdb = id.takeIf { it.startsWith("tmdb:") }?.removePrefix("tmdb:")?.toIntOrNull() ?: return null
        return try {
            withTimeoutOrNull(POST_PLAY_META_MS) { people.imdbId(tmdb, type) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun reasonOf(reason: SuggestionReason): Pair<String, String> = when (reason) {
        is SuggestionReason.SameCollection -> SuggestionReasons.COLLECTION to reason.name
        is SuggestionReason.SameDirector -> SuggestionReasons.DIRECTOR to reason.name
        is SuggestionReason.SameCreator -> SuggestionReasons.CREATOR to reason.name
        is SuggestionReason.SameWriter -> SuggestionReasons.WRITER to reason.name
        is SuggestionReason.SameLeadCast -> SuggestionReasons.CAST to reason.name
    }

    /** TMDB's id for [id] (an IMDb or `tmdb:` id) of [type]; null when TMDB has none. */
    private suspend fun tmdbIdOf(id: String, type: String): Int? {
        if (id.startsWith("tmdb:")) return id.removePrefix("tmdb:").toIntOrNull()
        val imdb = id.takeIf { it.startsWith("tt") } ?: return null
        val key = approvalTypeKey(type, imdb)
        if (key in tmdbIdsOfImdb) return tmdbIdsOfImdb[key]
        return try {
            people.tmdbId(imdb, type).also { tmdbIdsOfImdb[key] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // Not kept: asked again next time.
        }
    }

    // --- Watch progress ---

    /**
     * Continue Watching, newest first: titles in progress and Next Up episodes that have aired.
     * A show that shuffles is marked [ProgressSummary.shuffle], and shows as on the Android TV's
     * Home ([continueWatchingRows]).
     */
    fun continueWatching(): List<ProgressSummary> = continueWatchingRows().first

    /**
     * Next Up episodes not aired yet, soonest first, for Home's Upcoming row: only with the
     * profile's Continue Watching order set to a separate Upcoming row (else they are in
     * [continueWatching], or left out with unaired Next Up turned off).
     */
    fun upcomingEpisodes(): List<ProgressSummary> = continueWatchingRows().second

    /**
     * Continue Watching and the Upcoming row by the profile's synced layout settings, as the
     * Android TV's (`show_unaired_next_up`, `continue_watching_sort_mode`; see
     * [WatchHistory.continueWatchingRows]): which entries the progress holds is unchanged.
     *
     * A show that shuffles shows as on the Android TV's Home (#1639; [ShuffleContinueWatching]):
     * caught up, it keeps a card while it shuffles, and its Next Up card names Home's own
     * shuffled pick ([ProgressSummary.shufflePick]) for this visit ([beginShuffleHomeVisit])
     * once its episodes are known, which the card plays. Only what shows changes; nothing here is
     * saved.
     */
    private fun continueWatchingRows(): Pair<List<ProgressSummary>, List<ProgressSummary>> {
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        val layout = layout()
        val saved = if (shuffleAvailable) shuffleShows.of(shuffleProfile).filterValues { it.enabled } else emptyMap()
        val shuffling = saved.keys
        val pattern = layout.customPosterPatternFor(CustomPosterScreens.CONTINUE_WATCHING)
        val tmdb = tmdbSettings()
        // The shows whose Next Up card shows Home's pick.
        val picked = HashSet<String>()
        fun shown(entry: ProgressEntry): ProgressEntry {
            if (!entry.upNext || entry.contentType == "movie" || entry.contentId !in shuffling) return entry
            val videos = metas[entry.contentId]?.videos ?: showEpisodes[entry.contentId] ?: return entry
            val watched = ShuffleContinueWatching.watchedEpisodes(videos, progress.watched.toSet())
            val pick = episodeShuffle.select(
                currentSlot, entry.contentId, videos, saved[entry.contentId]?.includeWatched ?: false, watched,
                surface = ShuffleSurface.HOME, visit = homeShuffleVisit
            ) ?: return entry
            picked += entry.contentId
            return ShuffleContinueWatching.withPick(entry, pick)
        }
        fun summaries(entries: List<ProgressEntry>) = parental.filterNow(
            entries.map { entry ->
                entry.toProgressSummary(
                    shuffle = entry.contentType != "movie" && entry.contentId in shuffling,
                    upcoming = WatchHistory.isUpcoming(entry, today),
                    thumbnail = entry.episodeThumbnail ?: metas[entry.contentId]?.videos?.firstOrNull { it.id == entry.videoId }?.thumbnail,
                    customPoster = pattern?.let { CustomPosters.of(it, entry.contentId, entry.contentId.takeIf { id -> id.startsWith("tt") }, entry.contentType)?.poster },
                    art = continueWatchingArtOf(entry, tmdb),
                    shufflePick = entry.contentId in picked,
                )
            },
            limits()
        )
        val days = trackingOptions().continueWatchingDays
        val cutoff = if (days <= 0) Long.MIN_VALUE else now() - days * 86_400_000L
        val cards = ShuffleContinueWatching.caughtUpCards(progress, shuffling, cutoff) { saved[it]?.removedAt ?: 0L }
        val dismissals = nextUpDismissals()
        val visible = ShuffleContinueWatching.withoutRemoved(progress, shuffling) { saved[it]?.removedAt ?: 0L }
            .let { file -> file.copy(entries = file.entries.filterNot { hiddenByDismissal(it, dismissals, today) }) }
        val display = ShuffleContinueWatching.withCards(visible, cards).let { file -> file.copy(entries = file.entries.map(::shown)) }
        val (main, upcoming) = WatchHistory.continueWatchingRows(display, today, layout.showUnairedNextUp, layout.continueWatchingSortMode)
        return summaries(main) to summaries(upcoming)
    }

    /**
     * Home is shown again: a shuffling show's Continue Watching card picks another episode, as
     * each visit to the Android TV's Home does. Read [continueWatching] again after.
     */
    fun beginShuffleHomeVisit() {
        homeShuffleVisit++
    }

    /**
     * Saves how far [videoId] of [contentId] has played. Needs the title's detail page opened
     * through [meta] first; otherwise it is ignored. Finishing an episode makes the next one
     * Next Up, as on the other apps.
     */
    fun recordProgress(contentId: String, videoId: String, positionMs: Long, durationMs: Long) {
        recordScreenTime(positionMs)
        val target = targetFor(contentId, videoId) ?: return
        val before = progress
        update(WatchHistory.record(progress, target, positionMs, durationMs, now = now()))
        // Only what progress.json took: opening a stream and closing it straight away isn't a place to resume.
        if (progress != before) {
            devicePositions.update { it.with(DevicePosition(target.contentId, target.videoId, positionMs, durationMs, now())) }
        }
        // Playing the show again brings its Next Up back, as on the Android TV.
        if (progress != before) clearNextUpDismissal(target.contentId, target.contentType)
        // The website's resume point follows, at most every 30 s, between started and 80%.
        tracker.savePosition(target, positionMs, durationMs)
    }

    /**
     * Counts viewing up to [positionMs] toward a kids profile's daily time. [recordProgress] does
     * this; playback that keeps no progress (a Live TV channel) calls it on its own, so its time
     * still counts.
     */
    fun recordScreenTime(positionMs: Long) {
        if (limits().rules != null) screenTime.report(currentSlot, positionMs, today())
    }

    /** Playback that keeps no progress stopped: the next report starts counting afresh. */
    fun screenTimeStopped() = screenTime.stopped()

    /**
     * Playback of [videoId] began, or carried on after a pause: the website (when paired) hears
     * it is playing. Like [recordProgress], needs the title's page opened through [meta].
     */
    fun playbackStarted(contentId: String, videoId: String, positionMs: Long, durationMs: Long) =
        scrobble(contentId, videoId, WebsiteScrobbleAction.START, positionMs, durationMs)

    /** Playback paused: the website moves its resume point here. */
    fun playbackPaused(contentId: String, videoId: String, positionMs: Long, durationMs: Long) {
        recordProgress(contentId, videoId, positionMs, durationMs)
        scrobble(contentId, videoId, WebsiteScrobbleAction.PAUSE, positionMs, durationMs)
    }

    /**
     * Playback ended at [positionMs] (the viewer left, or it reached the end): saved here, and
     * the website records the watch when it got to 80%. A finish shows here at once, Next Up
     * included; a stop the website doesn't take is kept and sent again before each read.
     */
    fun playbackStopped(contentId: String, videoId: String, positionMs: Long, durationMs: Long) {
        recordProgress(contentId, videoId, positionMs, durationMs)
        screenTime.stopped()
        scrobble(contentId, videoId, WebsiteScrobbleAction.STOP, positionMs, durationMs)
    }

    /**
     * Reads the website's watch state for the current profile (at most once a minute unless
     * [force]) and its Trakt, Simkl and MDBList (each at most every five minutes, [force] or not, but at
     * once after connecting it or opening the profile) and merges them into
     * Continue Watching, watched marks and Next Up, as the desktop does, by the profile's watch
     * progress source. Completes with whether Continue Watching changed; false with neither.
     */
    fun refreshWatchState(force: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val generation = profileGeneration
        val before = progress
        sendNextUpDismissals(currentSlot)
        if (generation != profileGeneration) return@run false
        returnUndismissed()
        // Tracker writes kept from earlier (this run or the last), every 15 minutes while they wait.
        outbox.drainIfDue(currentSlot)
        tracker.refresh(force)
        if (generation != profileGeneration) return@run false
        val options = trackingOptions()
        val snapshot = tracker.snapshot
        if (snapshot != null) {
            // The website's resume points by the watch progress source rules, as on the desktop:
            // all of them unless the profile chose a source it is connected to (Trakt, Simkl); its Next
            // Up while it is the source.
            val available = progressSources()
            val source = followSource(options)
            val projection = tracker.progress
            update(
                FetchWebsiteProgress.merge(
                    progress,
                    playbackForSource(FetchWebsiteProgress.entries(projection), source, available),
                    FetchWebsiteProgress.watchedIds(projection),
                    if (source == WatchProgressSourceOption.FETCH_WEBSITE) FetchWebsiteProgress.nextUp(projection, preferFurthest = false) else emptyList(),
                    FetchWebsiteProgress.movieWatchedAt(projection)
                )
            )
        }
        for (sync in syncs) {
            pullTracker(sync, generation, options)
            if (generation != profileGeneration) return@run false
        }
        // Next Up's episode lookups, all at once and each cut off, so they hold this back by
        // one slow addon at most.
        val learned = refreshAiring(force = WatchHistory.changedCaughtUp(before, progress), generation)
        // A shuffling show's episodes now known change its card (Home's pick) though the progress doesn't.
        progress != before || learned
    }

    /**
     * Tells the website (when paired), Trakt, Simkl and MDBList (when the profile is connected) what is
     * playing. Each records the watch itself from a stop at 80%; a tracker's stop at 80% that
     * fails is kept in the [outbox] and sent again later as a history write with its time, as
     * on the Android TV, as is AniList's or MyAnimeList's finished episode. A start or pause that
     * fails is dropped. Trakt hears an episode by its own numbering ([TraktLink.serviceItem]).
     */
    private fun scrobble(contentId: String, videoId: String, action: WebsiteScrobbleAction, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        // Writes kept from earlier get another chance with each playback event, when due (a
        // profile with only AniList or MyAnimeList connected has no minute poll to retry them).
        outbox.drainIfDue(currentSlot)
        val target = targetFor(contentId, videoId) ?: return
        val percent = if (WatchProgress.isFinishedAt(positionMs, durationMs, null)) 100f
        else (positionMs.toFloat() / durationMs * 100f).coerceIn(0f, 100f)
        if (tracker.paired) {
            // The profile playing now, even if another opens before this runs.
            val active = tracker
            scope.launch { active.scrobble(target, action, percent) }
        }
        val slot = currentSlot
        val at = now()
        val finished = action == WebsiteScrobbleAction.STOP && percent >= ANIME_WATCHED_PERCENT
        val imdb = imdbOf(contentId)
        // AniList and MyAnimeList hear of a finished episode, by the anime ids the title has or Simkl's mapping.
        if (finished) {
            val media = animeMedia(target, videoId)
            // Each under the sign-in it is heard under: one changed meanwhile isn't written to.
            for ((key, link) in listOf(ANILIST to aniList, MAL to mal)) {
                val signedIn = link.account(slot) ?: continue
                val connection = link.revision(slot)
                scope.launch {
                    val heard = try {
                        if (link === aniList) aniList.finished(slot, media, connection) else mal.finished(slot, media, connection)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    if (heard) outbox.drain(slot)
                    else if (link.revision(slot) == connection) outbox.keep(slot, playEntry(key, target, imdb, signedIn.userName, at))
                }
            }
        }
        // The trackers know the title by its IMDb id, which an addon's own id may not be.
        val item = imdb?.let { trackedItem(target.copy(contentId = it)) } ?: return
        val trackerAction = when (action) {
            WebsiteScrobbleAction.START -> ScrobbleAction.START
            WebsiteScrobbleAction.PAUSE -> ScrobbleAction.PAUSE
            WebsiteScrobbleAction.STOP -> ScrobbleAction.STOP
        }
        val addonEpisodes = target.episodes.toEpisodeMappingEntries()
        for (link in syncs.map { it.link }) {
            val signedIn = link.account(slot) ?: continue
            val connection = link.revision(slot)
            scope.launch {
                val sent = try {
                    link.withTokens(slot) { tokens ->
                        link.scrobble(tokens, trackerAction, link.serviceItem(tokens, item, addonEpisodes, videoId), percent)
                    } != null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (sent) outbox.drain(slot)
                // A finish that didn't get through waits, by the addon's numbers (mapped again when sent).
                else if (finished && link.revision(slot) == connection) outbox.keep(slot, playEntry(link.source.key, target, imdb, signedIn.userName, at))
            }
        }
    }

    /** A finished play of [target] for [provider]'s outbox, as the account [account] heard it. */
    private fun playEntry(provider: String, target: PlaybackTarget, imdb: String?, account: String?, at: Long) = OutboxEntry(
        id = WebsiteWatchTracker.newClientWriteId(),
        provider = provider,
        kind = OutboxKind.PLAY,
        contentId = target.contentId,
        contentType = target.contentType,
        imdbId = imdb,
        videoId = target.video?.id,
        season = target.video?.season,
        episode = target.video?.episode,
        title = target.name,
        atMs = at,
        account = account,
        keptAtMs = at
    )

    /**
     * Sends one of [slot]'s waiting tracker writes ([outbox]): how it went. A service the profile
     * isn't signed in to waits; one signed in to another account than it was made for drops it.
     */
    private suspend fun sendOutboxEntry(slot: Int, entry: OutboxEntry): OutboxOutcome {
        if (entry.provider == FETCH_WEBSITE_PROVIDER_STORAGE_ID) {
            // Only removals wait here: the website's finishes and marks wait in its tracker (watch-sync.md).
            val web = trackerFor(slot)
            if (!web.paired) return OutboxOutcome.WAITING
            return when (web.forgetPosition(entry.contentId, null, null, beforeMs = entry.atMs, forProfileId = entry.account)) {
                true -> OutboxOutcome.SENT
                false -> OutboxOutcome.DROPPED
                null -> OutboxOutcome.FAILED
            }
        }
        if (entry.provider == ANILIST || entry.provider == MAL) {
            val link: AccountLink<*> = if (entry.provider == ANILIST) aniList else mal
            val signedIn = link.account(slot) ?: return OutboxOutcome.WAITING
            if (!sameAccount(entry.account, signedIn.userName)) return OutboxOutcome.DROPPED
            if (entry.kind != OutboxKind.PLAY) return OutboxOutcome.DROPPED
            val media = animeMedia(entry)
            val heard = if (link === aniList) aniList.finished(slot, media) else mal.finished(slot, media)
            return if (heard) OutboxOutcome.SENT else OutboxOutcome.WAITING
        }
        val link = syncs.map { it.link }.firstOrNull { it.source.key == entry.provider } ?: return OutboxOutcome.DROPPED
        val signedIn = link.account(slot) ?: return OutboxOutcome.WAITING
        if (!sameAccount(entry.account, signedIn.userName)) return OutboxOutcome.DROPPED
        val imdb = entry.imdbId ?: return OutboxOutcome.DROPPED
        val done = when (entry.kind) {
            OutboxKind.FORGET -> link.withTokens(slot) { tokens -> link.forgetPlayback(tokens, imdb, entry.atMs) }
            OutboxKind.PLAY -> {
                val item = TrackedItem(imdb, if (entry.contentType == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, entry.season, entry.episode, entry.title)
                // Trakt's own numbering needs the episode list the title plays from: without it, later.
                val episodes = if (link === trakt && item.isEpisode) addonEpisodesOf(entry.contentId, entry.contentType) ?: return OutboxOutcome.FAILED else emptyList()
                link.withTokens(slot) { tokens -> link.recordPlay(tokens, link.serviceItem(tokens, item, episodes, entry.videoId), entry.atMs) }
            }
        }
        return if (done != null) OutboxOutcome.SENT else OutboxOutcome.WAITING
    }

    /** Whether the account now signed in is the one a write was kept for (a name not known on either side counts as it). */
    private fun sameAccount(kept: String?, now: String?): Boolean = kept == null || now == null || kept == now

    /**
     * The episode list [contentId] plays from, as the episode mapping reads it: its open page's,
     * Next Up's last lookup, else asked of the profile's addons; null when none could say.
     */
    private suspend fun addonEpisodesOf(contentId: String, contentType: String): List<com.fetch.tv.data.repository.EpisodeMappingEntry>? {
        val known = metas[contentId]?.videos ?: showEpisodes[contentId]
        if (!known.isNullOrEmpty()) return known.toEpisodeMappingEntries()
        val sources = installed.values.toList()
        if (sources.isEmpty()) return null
        val meta = try {
            withTimeoutOrNull(ROW_TIMEOUT_MS) { addons.meta(sources, contentType, contentId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return meta.videos.toEpisodeMappingEntries().takeIf { it.isNotEmpty() }
    }

    /** A waiting finish's episode, as the anime lookup reads it (see [animeMedia]). */
    private fun animeMedia(entry: OutboxEntry): TrackingMediaReference {
        val media = buildTrackingMediaReference(
            contentType = entry.contentType,
            parentMetaId = entry.contentId,
            videoId = entry.videoId,
            title = entry.title,
            seasonNumber = entry.season,
            episodeNumber = entry.episode
        )
        val imdb = entry.imdbId ?: return media
        return media.copy(ids = media.ids.mergeMissing(TrackingExternalIds(imdb = imdb)))
    }

    /** What is playing, as the anime lookup reads it: the addon's ids, its video id and any IMDb id. */
    private fun animeMedia(target: PlaybackTarget, videoId: String): TrackingMediaReference {
        val media = buildTrackingMediaReference(
            contentType = target.contentType,
            parentMetaId = target.contentId,
            videoId = videoId,
            title = target.name,
            seasonNumber = target.video?.season,
            episodeNumber = target.video?.episode
        )
        val imdb = imdbOf(target.contentId) ?: return media
        return media.copy(ids = media.ids.mergeMissing(TrackingExternalIds(imdb = imdb)))
    }

    /** Runs [block], dropping any failure but a cancellation. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** The profile's synced Settings › Tracking options; the defaults while unpaired. */
    private fun trackingOptions(): SyncedTrackingOptions =
        // Signing out keeps the settings file, so its choices must not outlive the pairing.
        if (account.isPaired) SyncedTrackingOptions.from(account.settings(currentSlot).settings) else SyncedTrackingOptions()

    /** The watch progress sources the open profile is connected to. */
    private fun progressSources(): Set<WatchProgressSourceOption> = buildSet {
        for (sync in syncs) if (sync.link.account(currentSlot) != null) add(sync.link.source)
        if (tracker.paired) add(WatchProgressSourceOption.FETCH_WEBSITE)
    }

    /**
     * The effective watch progress source, now. It can change without a sign-out here (Settings ›
     * Tracking changed on the website, say): the former source's resume points leave before
     * anything is merged. So do those of any other source the first time after the profile
     * opens, as the progress kept here may have been filled under another choice.
     */
    private fun followSource(options: SyncedTrackingOptions): WatchProgressSourceOption {
        val available = progressSources()
        val source = effectiveProgressSource(options.watchProgressSource, available)
        // The source the profile chose stays the same when it disconnects: what counts is
        // whether its resume points still do.
        val keep = source.takeIf { it in available }?.key
        if (!sourceApplied || keep != appliedKeep) update(WatchHistory.dropRemoteSources(progress, keep))
        // Another tracker is the source now (the chosen one disconnected, or the choice
        // changed): its last read was merged without its resume points, so read it again at the
        // next refresh rather than up to five minutes later.
        if (sourceApplied && keep != appliedKeep) syncs.firstOrNull { it.link.source.key == keep }?.pulledAt = 0L
        sourceApplied = true
        appliedKeep = keep
        return source
    }

    /**
     * Reads the open profile's Trakt, Simkl or MDBList ([sync]; at most every [TRACKER_PULL_INTERVAL_MS];
     * connecting it or opening the profile sets its `pulledAt` back to read it at once) and
     * takes it into Continue Watching as the desktop does: its watched marks always, its resume
     * points by the watch progress source rules, and, while it is the source, its Next Up and
     * the end of resume points it no longer lists or has since seen watched.
     */
    private suspend fun pullTracker(sync: TrackerSync, generation: Int, options: SyncedTrackingOptions) {
        val link = sync.link
        val slot = currentSlot
        if (link.account(slot) == null) {
            // Signed out by a refused scrobble or mark since the last refresh: its resume points
            // leave as with a sign-out here.
            followSource(options)
            return
        }
        val at = now()
        if (at - sync.pulledAt < TRACKER_PULL_INTERVAL_MS) return
        // A mark made by hand still on its way to the service: read once it has been sent.
        if (sync.writing || sync.writes.isNotEmpty()) return
        // Set before the read, so a service that is down isn't asked again every minute.
        sync.pulledAt = at
        val connection = link.revision(slot)
        val marks = sync.marks
        val pulled = try {
            link.withTokens(slot) { tokens -> link.playback(tokens) to link.watched(tokens) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // Another profile opened meanwhile: this is the last one's.
        if (generation != profileGeneration) return
        // A mark made by hand meanwhile: this read may not have it (an unmark would come back,
        // as the merge only adds watched marks). Read again next time.
        if (marks != sync.marks) {
            sync.pulledAt = 0L
            return
        }
        if (pulled == null || link.revision(slot) != connection) {
            // The service signed the profile out (or it was disconnected) while it was read: its
            // resume points leave as with a sign-out here. Unreachable, they stay until the next
            // read; connected to another account meanwhile, that account is read next time.
            if (link.account(slot) == null) followSource(trackingOptions())
            return
        }
        // The profile's choices as they are now, not as they were when the read began: a sync
        // meanwhile may have changed the source.
        val current = trackingOptions()
        val available = progressSources()
        val source = followSource(current)
        // Trakt numbers some shows (anime) unlike the addon they play from: its reads name the addon's episodes.
        val (remotePlayback, remote) = if (link === trakt) traktInAddonNumbers(slot, pulled.first, pulled.second, current) else pulled
        if (generation != profileGeneration) return
        val entries = remotePlayback.mapNotNull { it.toProgressEntry(link.source.key) }
        val playback = playbackForSource(entries, source, available)
            .groupBy { it.contentId }.map { (_, list) -> list.maxBy { it.lastWatched } }
        val watched = remote.videoIds()
        var merged = WatchHistory.mergeRemote(progress, playback, watched)
        if (source == link.source) {
            merged = WatchHistory.pruneRemote(merged, source.key, entries.mapTo(mutableSetOf()) { it.videoId }, watched, remote.watchedAt)
            // Only shows inside the Continue Watching window: older ones wouldn't show.
            val days = current.continueWatchingDays
            val cutoff = if (days <= 0) Long.MIN_VALUE else now() - days * 86_400_000L
            merged = WatchHistory.mergeNextUp(merged, remote.nextUp(current.nextUpFromFurthest).filter { it.at >= cutoff })
        }
        update(merged)
    }

    /**
     * Trakt's resume points and history with the episodes of the shows Continue Watching could
     * show (those with a resume point, and each show's Next Up seed inside the window; at most
     * [TRAKT_REMAP_SHOWS]) in the addon's numbering, as the Android TV's `TraktProgressService`
     * maps them. A show whose episode lists can't be read now stays in Trakt's numbering.
     */
    private suspend fun traktInAddonNumbers(slot: Int, playback: List<RemotePlayback>, watched: RemoteWatched, options: SyncedTrackingOptions): Pair<List<RemotePlayback>, RemoteWatched> {
        val days = options.continueWatchingDays
        val cutoff = if (days <= 0) Long.MIN_VALUE else now() - days * 86_400_000L
        val shows = (playback.filter { !it.item.isMovie }.map { it.item.imdbId } +
            watched.nextUp(options.nextUpFromFurthest).filter { it.at >= cutoff }.map { it.contentId })
            .distinct().take(TRAKT_REMAP_SHOWS)
        if (shows.isEmpty()) return playback to watched
        val numberings = coroutineScope {
            shows.map { imdb ->
                async {
                    val addon = traktNumberings[imdb] ?: addonEpisodesOf(imdb, "series")?.also { traktNumberings[imdb] = it } ?: return@async null
                    val traktSide = trakt.withTokens(slot) { tokens -> trakt.episodesOf(tokens, imdb) }.orEmpty()
                    if (traktSide.isEmpty()) null else imdb to ShowNumberings(addon, traktSide)
                }
            }.awaitAll().filterNotNull().toMap()
        }
        return remapTraktReads(playback, watched, numberings)
    }

    /** For tests: whether playback of [videoId] in [contentId] would be saved. */
    internal fun hasPlaybackTarget(contentId: String, videoId: String): Boolean = targetFor(contentId, videoId) != null

    private fun targetFor(contentId: String, videoId: String): PlaybackTarget? {
        val meta = metas[contentId] ?: return null
        val episodes = meta.videos.filter { it.season != null && it.episode != null }
        return PlaybackTarget(
            contentId = meta.id,
            contentType = meta.rawType,
            name = meta.name,
            poster = meta.poster,
            backdrop = meta.background,
            logo = meta.logo,
            video = episodes.firstOrNull { it.id == videoId },
            episodes = episodes
        )
    }

    /**
     * Turns caught-up shows (a finished episode, here or on the website) into Next Up for the
     * episode after, looking each show's episode list up at most every [AIRING_RECHECK_MS]
     * unless it is in [force]. A lookup that fails is tried again next time. True when a show
     * that shuffles had its episodes looked up for the first time ([showEpisodes]).
     */
    private suspend fun refreshAiring(force: Set<String>, generation: Int): Boolean {
        val at = now()
        val shows = (progress.caughtUp.map { Triple(it.contentId, it.contentType, it.name) } +
            progress.entries.filter { it.upNext && it.contentType != "movie" }.map { Triple(it.contentId, it.contentType, it.name) })
            .distinctBy { it.first }
            .filter { (id, _, _) -> id in force || at - (airingChecked[id] ?: 0L) >= AIRING_RECHECK_MS }
        val sources = installed.values.toList()
        // All at once, each cut off after [ROW_TIMEOUT_MS].
        val looked = coroutineScope {
            shows.map { show ->
                async {
                    try {
                        withTimeoutOrNull(ROW_TIMEOUT_MS) {
                            // A show only on a media server lists its episodes there.
                            if (ServerItemRef.isServerId(show.first)) servers.details(currentSlot, show.first)
                            else addons.meta(sources, show.second, show.first)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }?.let { show to it }
                }
            }.awaitAll().filterNotNull()
        }
        // Another profile opened meanwhile: these are the last one's shows.
        if (generation != profileGeneration) return false
        val shuffling = if (shuffleAvailable) shuffleShows.of(shuffleProfile).filterValues { it.enabled }.keys else emptySet()
        var learned = false
        for ((show, meta) in looked) {
            val (id, type, name) = show
            airingChecked[id] = at
            if (meta.videos.isEmpty()) continue
            if (showEpisodes.put(id, meta.videos) == null && id in shuffling) learned = true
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
                episodes = meta.videos.filter { it.season != null && it.episode != null }
            )
            update(WatchHistory.refreshShow(progress, target, now(), fromFurthest = false))
        }
        return learned
    }

    /** Where to resume [videoId], in seconds; 0 to start from the beginning. */
    fun resumeSeconds(videoId: String): Long = WatchHistory.resumeSeconds(progress, videoId) ?: 0

    /**
     * Where to resume [videoId]: seconds from a position kept here, else the percentage Trakt
     * keeps (its resume points have no length), for the player to turn into a time once it
     * knows the stream's. Both 0 to start from the beginning.
     */
    fun resumePoint(videoId: String): ResumePoint {
        // "This Apple TV" answered to "Resume from where?", while the other position still leads.
        if (resumeAnswers[resumeAnswerKey(videoId)] == true) {
            ResumeChoices.choice(progress, devicePositions.positions, videoId)?.let { return ResumePoint(it.deviceMs / 1_000.0, 0.0) }
        }
        WatchHistory.resumeSeconds(progress, videoId)?.let { return ResumePoint(it.toDouble(), 0.0) }
        val start = WatchHistory.resumeStart(progress, videoId)
        val percent = start?.takeIf { it.endsWith("%") }?.dropLast(1)?.toDoubleOrNull() ?: 0.0
        return ResumePoint(0.0, percent)
    }

    /**
     * "Resume from where?", as the Android TV asks: [videoId] would resume from a newer position
     * set elsewhere, more than two minutes from where this Apple TV stopped it. Null when there's
     * nothing to ask, or it was answered since the app opened. It only chooses where one playback
     * starts: the progress kept and synced stays as it is until that playback reports its own.
     */
    fun resumeChoice(videoId: String): ResumeChoiceSummary? {
        if (resumeAnswers.containsKey(resumeAnswerKey(videoId))) return null
        return ResumeChoices.choice(progress, devicePositions.positions, videoId)?.toSummary()
    }

    /** The answer to [resumeChoice]: [thisDevice] resumes from this Apple TV's position ([resumePoint]). */
    fun answerResumeChoice(videoId: String, thisDevice: Boolean) {
        resumeAnswers[resumeAnswerKey(videoId)] = thisDevice
    }

    private fun resumeAnswerKey(videoId: String) = "$currentSlot|$videoId"

    /**
     * Marks [videoIds] of [contentId] (a show's episodes; none for a movie) watched or unwatched
     * by hand, as the other apps' "Mark as watched" does: here at once, and on the website (when
     * paired, which keeps a mark it doesn't take yet and sends it again), Trakt, Simkl and MDBList (when
     * connected). Needs the title's page opened through [meta]; that page with the new marks.
     */
    fun setWatched(contentId: String, videoIds: List<String>, watched: Boolean): MetaDetail? =
        mark(contentId, videoIds, watched, whenWatched = null)

    /**
     * [setWatched] with the watch logged at another time than now, as the Android TV's "Mark as
     * watched on…": [choice] is [WatchedOnChoice.RELEASE] (each video's release date, now for one with
     * none), [WatchedOnChoice.UNKNOWN] (watched, nobody knows when: now, and the website records it as
     * unknown) or [WatchedOnChoice.DAY] with [day] (`yyyy-MM-dd`, at its local noon). Never in the
     * future. The website, Trakt and Simkl get the time; MDBList, which takes none, gets now. Here
     * it counts as watched now, as any mark made by hand does. Only marks; null as [setWatched].
     */
    fun setWatchedOn(contentId: String, videoIds: List<String>, choice: String, day: String?): MetaDetail? {
        val whenWatched = when (choice) {
            WatchedOnChoice.RELEASE -> WatchedWhen.ReleaseDate
            WatchedOnChoice.DAY -> WatchedWhen.On(day?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: return null)
            else -> WatchedWhen.Unknown
        }
        return mark(contentId, videoIds, watched = true, whenWatched = whenWatched)
    }

    /** Whether [videoId] of [contentId] (the title itself for a movie) has a release date before now, for "Release date". */
    fun hasReleaseDate(contentId: String, videoId: String): Boolean {
        val meta = metas[contentId] ?: return false
        val released = meta.videos.firstOrNull { it.id == videoId }?.released ?: meta.released.takeIf { videoId == contentId }
        return releaseWatchedAt(released, now()) != null
    }

    private fun mark(contentId: String, videoIds: List<String>, watched: Boolean, whenWatched: WatchedWhen?): MetaDetail? {
        val meta = metas[contentId] ?: return null
        val episodes = meta.videos.filter { it.season != null && it.episode != null }
        val base = PlaybackTarget(meta.id, meta.rawType, meta.name, meta.poster, meta.background, meta.logo, video = null, episodes = episodes)
        val targets = if (videoIds.isEmpty()) listOf(base) else episodes.filter { it.id in videoIds }.map { base.copy(video = it) }
        val before = progress.watched.toSet()
        val changed = targets.filter { (it.videoId in before) != watched }
        // "Mark as watched on…": when each was watched; none for a plain mark, which is now.
        val markedAt = now()
        val times: Map<String, Long> = if (whenWatched == null) emptyMap() else changed.associate { target ->
            target.videoId to watchedAtFor(whenWatched, target.video?.released ?: meta.released, markedAt)
        }
        val unknown = whenWatched == WatchedWhen.Unknown
        if (changed.isNotEmpty()) {
            update(WatchHistory.setWatched(progress, base, targets.map { it.videoId }, watched, now()))
            devicePositions.update { kept -> kept.without(targets.map { it.videoId }) }
            if (watched) clearNextUpDismissal(contentId, base.contentType)
            if (tracker.paired) {
                // The profile marking now, even if another opens before this runs.
                val active = tracker
                scope.launch {
                    changed.forEach { target ->
                        quietly { active.setWatched(target, watched, atMs = times[target.videoId], dateUnknown = unknown) }
                    }
                }
            }
            val slot = currentSlot
            // A title from a media server: its server hears the mark too, as on the Android TV
            // (`ServerWatched`); a write it doesn't take is dropped, its next read here shows what it holds.
            // The trackers know the title by its IMDb id, which an addon's own id may not be.
            val imdb = imdbOf(contentId)
            if (ServerItemRef.isServerId(contentId)) {
                scope.launch { changed.forEach { target -> quietly { servers.setPlayed(slot, target.videoId, watched) } } }
            } else if (imdb != null && servers.enabled(slot).isNotEmpty()) {
                // A catalog title: each server's copy of it, found by IMDb id as its sources are,
                // hears the mark too (`ServerWatched.mirror`). One that fails is left as it is.
                scope.launch {
                    changed.forEach { target ->
                        val video = target.video
                        val serverId = if (video == null) imdb else "$imdb:${video.season}:${video.episode}"
                        quietly { servers.mirrorPlayed(slot, base.contentType, serverId, watched) }
                    }
                }
            }
            val items = changed.mapNotNull { target ->
                imdb?.let { trackedItem(target.copy(contentId = it)) }?.let { Triple(it, target.video?.id, times[target.videoId]) }
            }
            val addonEpisodes = episodes.toEpisodeMappingEntries()
            for (sync in syncs) {
                val link = sync.link
                if (items.isEmpty() || link.account(slot) == null) continue
                // For the account connected now: a sign-out or another account meanwhile drops
                // what is still to send, rather than writing it to them.
                val connection = link.revision(slot)
                sync.queueWrite {
                    // One at a time, each on its own: one that fails doesn't stop the rest.
                    for ((addonItem, videoId, at) in items) {
                        if (link.revision(slot) != connection) break
                        quietly {
                            link.withTokens(slot) { tokens ->
                                // Trakt hears an episode by its own numbering ([TraktLink.serviceItem]).
                                val item = link.serviceItem(tokens, addonItem, addonEpisodes, videoId)
                                // A time other than now: Trakt and Simkl take it; MDBList takes none.
                                when {
                                    at == null || !watched -> link.setHistory(tokens, item, watched)
                                    link === trakt -> trakt.client.addToHistory(tokens, item, at)
                                    link === simkl -> simkl.client.addToHistory(tokens, item, at)
                                    else -> link.setHistory(tokens, item, watched)
                                }
                            }
                        }
                    }
                }
            }
        }
        // The page as shown, with TMDB's details when it was opened with them.
        return (tmdbMetas[contentId] ?: meta).toDetail(progress.watched.toSet(), tmdbRating = tmdbRatings[contentId])
    }

    /**
     * One tracker's state for the open profile: when it was last read, and the history writes
     * from marks made by hand, sent in the order they were made.
     */
    private inner class TrackerSync(val link: TrackerLink<*>) {
        /** When it was last read; 0 to read it at the next [refreshWatchState]. */
        var pulledAt = 0L

        val writes = ArrayDeque<suspend () -> Unit>()
        var writing = false
            private set

        /**
         * Bumped when a mark made by hand is queued for this service and again when it has been
         * sent: a read that began before either is older than what shows, and isn't merged.
         */
        var marks = 0
            private set

        fun queueWrite(write: suspend () -> Unit) {
            writes.addLast(write)
            marks++
            if (writing) return
            writing = true
            scope.launch {
                try {
                    while (true) {
                        val next = writes.removeFirstOrNull() ?: break
                        try {
                            next()
                        } finally {
                            marks++
                        }
                    }
                } finally {
                    writing = false
                }
            }
        }
    }

    /**
     * Takes [contentId] off Continue Watching until it is watched again. False when a shuffling
     * show's caught-up card couldn't be noted as removed, so it would stay: the app says so.
     */
    fun hideFromContinueWatching(contentId: String): Boolean {
        // A caught-up show's card while it shuffles has no entry to hide: its shuffle notes it.
        val noted = if (progress.entries.none { it.contentId == contentId } && progress.caughtUp.any { it.contentId == contentId }) {
            shuffleShows.removeCard(shuffleProfile, contentId, now())
        } else {
            true
        }
        // Before the card goes, as the Android TV does: the synced dismissal keeps the show's Next Up
        // off the profile's other devices too.
        progress.entries.firstOrNull { it.contentId == contentId && !it.hidden }?.let(::dismissalOf)?.let { dismissal ->
            editDismissals(contentId) { it.dismissing(dismissal) }
        }
        update(WatchHistory.hide(progress, contentId, now = now()))
        devicePositions.update { it.withoutTitle(contentId) }
        forgetResumePoints(contentId)
        return noted
    }

    // --- Shows hidden from Next Up (`trakt_settings.dismissed_next_up_keys`; watch-sync.md) ---

    /** The open profile's dismissals: the synced ones, with those made here that the website doesn't have yet. */
    private fun nextUpDismissals(): NextUpDismissals =
        PendingNextUpDismissals(dismissalFile().pending).over(SyncedNextUpDismissals.from(syncedJson()))

    private fun dismissalFile(slot: Int = currentSlot): NextUpDismissalFile = dismissalStore.read(slot, account.knownProfileId(slot))

    /** Whether [dismissals] hides [entry]: a Next Up only, never something part watched. */
    private fun hiddenByDismissal(entry: ProgressEntry, dismissals: NextUpDismissals, today: LocalDate): Boolean =
        NextUpHiding.hides(dismissals, entry, today)

    /** What removing [entry]'s card dismisses; null for a movie. */
    private fun dismissalOf(entry: ProgressEntry): NextUpDismissal? =
        NextUpHiding.dismissalOf(entry, Clock.System.todayIn(TimeZone.currentSystemDefault()), now())

    /**
     * Changes the open profile's dismissals for [contentId]: here at once, and in its synced
     * settings, tried again with each [refreshWatchState] until the website has it.
     */
    private fun editDismissals(contentId: String, change: (PendingNextUpDismissals) -> PendingNextUpDismissals) {
        val slot = currentSlot
        val file = dismissalFile(slot)
        val changed = change(PendingNextUpDismissals(file.pending))
        val dismissed = changed.byContentId[contentId.trim()] != null
        dismissalStore.write(slot, file.copy(pending = changed.byContentId, here = if (dismissed) file.here + contentId else file.here))
        scope.launch { sendNextUpDismissals(slot) }
    }

    private val dismissalLock = Mutex()

    private suspend fun sendNextUpDismissals(slot: Int) = quietly {
        dismissalLock.withLock {
            val profileId = account.knownProfileId(slot)
            val sent = PendingNextUpDismissals(dismissalFile(slot).pending)
            if (sent.isEmpty) return@withLock
            val saved = if (account.isPaired) account.editSettings(slot) { sent.applyTo(it) } else deviceSettings.edit(slot) { sent.applyTo(it) }
            if (!saved || account.knownProfileId(slot) != profileId) return@withLock
            val now = dismissalFile(slot)
            dismissalStore.write(slot, now.copy(pending = PendingNextUpDismissals(now.pending).after(sent).byContentId))
        }
    }

    private fun clearNextUpDismissal(contentId: String, contentType: String) {
        if (contentType == "movie" || contentId.trim() !in nextUpDismissals().byContentId) return
        editDismissals(contentId) { it.restoring(contentId) }
    }

    /**
     * The Next Up cards removed here come back once their dismissal is gone (restored or played on
     * another device) or no longer holds (the episode aired), as on the Android TV.
     */
    private fun returnUndismissed() {
        val file = dismissalFile()
        if (file.here.isEmpty()) return
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        val back = NextUpHiding.returning(file.here, progress, nextUpDismissals(), today)
        if (back.isEmpty()) return
        update(back.fold(progress) { held, id -> WatchHistory.unhideNextUp(held, id) })
        dismissalStore.write(currentSlot, file.copy(here = file.here - back))
    }

    /** The shows removed from Continue Watching whose Next Up stays hidden, newest first (Settings › Hidden from Up Next). */
    fun hiddenNextUp(): List<HiddenNextUpSummary> =
        nextUpDismissals().all.map { HiddenNextUpSummary(it.contentId, it.title ?: progress.entries.firstOrNull { entry -> entry.contentId == it.contentId }?.name ?: it.contentId) }

    /** Brings [contentId]'s Next Up back, here and on the profile's other devices. */
    fun restoreNextUp(contentId: String) {
        editDismissals(contentId) { it.restoring(contentId) }
        returnUndismissed()
    }

    /**
     * The played state of a server title [meta] as its server has it, into this profile's
     * watched marks, as the Android TV's `ServerUserStateProjection` does when a server title's
     * details load: played there and not here, marked here; unplayed there and marked here,
     * unmarked. Only marks change (nothing is sent anywhere, and Continue Watching isn't moved):
     * these titles never reach the website or a tracker (watch-sync.md). A server that doesn't
     * answer in time changes nothing.
     */
    private suspend fun takeServerPlayedState(meta: Meta) {
        val slot = currentSlot
        val generation = profileGeneration
        val states = withTimeoutOrNull(SERVER_STATE_MS) { servers.playedStates(slot, meta.id) } ?: return
        if (states.isEmpty() || generation != profileGeneration) return
        val watched = progress.watched.toSet()
        val played = states.filter { (id, on) -> on && id !in watched }.keys
        val unplayed = states.filter { (id, on) -> !on && id in watched }.keys
        if (played.isEmpty() && unplayed.isEmpty()) return
        update(progress.copy(watched = progress.watched.filter { it !in unplayed } + played))
    }

    /**
     * The resume points for [contentId] leave the website (when paired) and Trakt, Simkl and
     * MDBList (when connected) too, as the Android TV's removal does
     * (`WatchProgressRepositoryImpl.removeProgress`): every episode's. One that can't go now is
     * kept in the [outbox] and sent again, sparing a point saved after the removal; meanwhile the
     * hidden entry's removal time keeps their older points out of Continue Watching here.
     */
    private fun forgetResumePoints(contentId: String) {
        val slot = currentSlot
        val at = now()
        fun forgetEntry(provider: String, account: String?, imdb: String?) = OutboxEntry(
            id = WebsiteWatchTracker.newClientWriteId(),
            provider = provider,
            kind = OutboxKind.FORGET,
            contentId = contentId,
            contentType = progress.entries.firstOrNull { it.contentId == contentId }?.contentType ?: "series",
            imdbId = imdb,
            atMs = at,
            account = account,
            keptAtMs = at
        )
        if (tracker.paired && fetchWebsiteContentId(contentId) != null) {
            // The profile removing now, even if another opens before this runs.
            val active = tracker
            val websiteProfile = account.knownProfileId(slot)
            scope.launch {
                if (active.forgetPosition(contentId, null, null) == null) {
                    outbox.keep(slot, forgetEntry(FETCH_WEBSITE_PROVIDER_STORAGE_ID, websiteProfile, null))
                }
            }
        }
        // The trackers know the title by its IMDb id, which an addon's own id may not be.
        val imdb = contentId.takeIf { it.startsWith("tt") } ?: imdbOf(contentId) ?: return
        for (link in syncs.map { it.link }) {
            val signedIn = link.account(slot) ?: continue
            val connection = link.revision(slot)
            scope.launch {
                val done = try {
                    link.withTokens(slot) { tokens -> link.forgetPlayback(tokens, imdb, null) } != null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (!done && link.revision(slot) == connection) outbox.keep(slot, forgetEntry(link.source.key, signedIn.userName, imdb))
            }
        }
    }

    /** Cancels everything in flight; the kit can't be used afterwards. */
    fun close() = scope.cancel()

    // --- Title page and poster menus: what Play starts, ratings and watched marks (Apple TV parity) ---

    /**
     * What show [contentId]'s Play starts when Continue Watching has nothing for it, as the
     * Android TV's next-to-watch ([NextToWatch]): its part-watched episode, the one after the
     * episode watched last, else its first (or the addon's default). Null for a movie, a show
     * listing no episodes, or a title whose page wasn't opened through [meta]. Reads the
     * progress only; changes nothing.
     */
    fun nextToWatch(contentId: String): NextToWatchSummary? {
        val meta = metas[contentId] ?: return null
        val episodes = meta.videos.filter { it.season != null && it.episode != null }
        if (episodes.isEmpty()) return null
        val entry = progress.entries.firstOrNull { it.contentId == contentId }
        return NextToWatch.pick(
            episodes, entry, progress.watched.toSet(), meta.behaviorHints?.defaultVideoId,
            fromFurthest = trackingOptions().nextUpFromFurthest,
            today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        )?.toSummary()
    }

    /** [block]'s answer, or null when it failed (a cancellation still cancels). */
    private suspend fun <T> readQuietly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The trackers a rating goes to, connected now: Trakt, then Simkl. Empty: no Rate. */
    val ratingProviders: List<String>
        get() = buildList {
            if (trakt.available && trakt.account(currentSlot) != null) add("Trakt")
            if (simkl.available && simkl.account(currentSlot) != null) add("Simkl")
        }

    /** Ratings made here, by profile and title, until a read sees them (Simkl's library can lag). */
    private val ratedHere = HashMap<String, Int>()

    /**
     * The open profile's rating of [id] (the show or movie, never an episode): Trakt's, else
     * Simkl's; 0 when it has none or none can be read.
     */
    fun titleRating(type: String, id: String, completion: (TitleRatingSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val providers = ratingProviders
        if (providers.isEmpty()) error(RatingMessages.NOT_CONNECTED)
        val imdb = imdbOf(id) ?: error(RatingMessages.NOT_RATABLE)
        val slot = currentSlot
        ratedHere["$slot|$imdb"]?.let { return@run TitleRatingSummary(it, providers) }
        val isMovie = type == "movie"
        val rating = readQuietly { trakt.withTokens(slot) { tokens -> trakt.client.rating(tokens, imdb, isMovie) } }
            ?: readQuietly { simkl.withTokens(slot) { tokens -> simkl.client.rating(tokens, imdb, isMovie) } }
        TitleRatingSummary(rating ?: 0, providers)
    }

    /**
     * Rates [id] 1 to 10 on every connected tracker that takes ratings, or takes the rating off
     * ([rating] 0), as the Android TV's rating picker does. Fails when none took it.
     */
    fun rateTitle(type: String, id: String, name: String, rating: Int, completion: (TitleRatingSummary?, String?) -> Unit): FetchRequest =
        run(completion) {
            val limits = limits()
            if (limits.filters || limits.rules != null) error(RatingMessages.BLOCKED)
            val providers = ratingProviders
            if (providers.isEmpty()) error(RatingMessages.NOT_CONNECTED)
            val imdb = imdbOf(id) ?: error(RatingMessages.NOT_RATABLE)
            require(rating in 0..10) { "A rating is 1 to 10" }
            val value = rating.takeIf { it > 0 }
            val item = TrackedItem(imdb, if (type == "movie") TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, title = name)
            val slot = currentSlot
            var saved = false
            var failure: Exception? = null
            for (write in listOf<suspend () -> Boolean?>(
                { trakt.withTokens(slot) { tokens -> trakt.client.setRating(tokens, item, value) } },
                { simkl.withTokens(slot) { tokens -> simkl.client.setRating(tokens, item, value, now()) } },
            )) {
                try {
                    if (write() == true) saved = true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
            if (!saved) throw failure ?: IllegalStateException(RatingMessages.REJECTED)
            ratedHere["$slot|$imdb"] = rating
            TitleRatingSummary(rating, providers)
        }

    /**
     * Whether a poster's title is watched, as its menu says it: a movie marked watched, or a show
     * whose every listed episode is (known once its page was read; otherwise not).
     */
    fun titleWatched(type: String, id: String): Boolean {
        if (type == "movie") return id in progress.watched
        val meta = metas[id] ?: return false
        val watched = progress.watched.toSet()
        val episodes = meta.videos.filter { (it.season ?: 0) > 0 && it.episode != null && it.available != false }
        return episodes.isNotEmpty() && episodes.all { it.id in watched }
    }

    /**
     * Marks a poster's title watched or unwatched, as its menu does on the Android TV: a movie,
     * or every listed episode of a show (specials aside). Reads the title first when its page
     * wasn't, then goes through [setWatched], so it reaches the website and the trackers the same way.
     */
    fun setTitleWatched(type: String, id: String, watched: Boolean, completion: (Boolean?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = metas[id] ?: loadMeta(type, id)
        val episodes = meta.videos.filter { (it.season ?: 0) > 0 && it.episode != null && it.available != false }
        val videoIds = if (type == "movie" || episodes.isEmpty()) emptyList() else episodes.map { it.id }
        setWatched(meta.id, videoIds, watched) != null
    }

    /**
     * The networks and studios a title's page names (TMDB's, as the profile's switches allow),
     * networks first, three of each, that TMDB knows by id, so each opens its titles
     * ([companyPage]), as the Android TV's company logos. Needs the page opened through [meta].
     */
    fun titleCompanies(contentId: String): List<CompanySummary> {
        val meta = tmdbMetas[contentId] ?: metas[contentId] ?: return emptyList()
        fun of(list: List<com.fetch.tv.domain.model.MetaCompany>, kind: String) = list
            .filter { it.name.isNotBlank() && it.tmdbId != null }
            .distinctBy { it.tmdbId }
            .take(3)
            .map { CompanySummary(kind, it.tmdbId!!, it.name, it.logo?.takeIf { logo -> logo.isNotBlank() }) }
        return of(meta.networks, CompanySummary.KIND_NETWORK) + of(meta.productionCompanies, CompanySummary.KIND_COMPANY)
    }

    /**
     * A page of a studio's or network's titles on TMDB, as the Android TV's TmdbEntityBrowseScreen
     * rows: a network's shows, or a studio's movies ([movies]) or shows; most popular first, or
     * best rated ([topRated], with enough votes to count). Needs the profile's TMDB key; the
     * profile's parental limits apply.
     */
    fun companyPage(
        kind: String,
        tmdbId: Int,
        movies: Boolean,
        topRated: Boolean,
        page: Int,
        language: String,
        completion: (FolderPage?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val network = kind == CompanySummary.KIND_NETWORK
        val source = TmdbCollectionSource(
            sourceType = if (network) TmdbCollectionSourceType.NETWORK else TmdbCollectionSourceType.COMPANY,
            title = "",
            tmdbId = tmdbId,
            mediaType = if (network || !movies) TmdbCollectionMediaType.TV else TmdbCollectionMediaType.MOVIE,
            sortBy = if (topRated) TmdbCollectionSort.VOTE_AVERAGE_DESC.value else TmdbCollectionSort.POPULAR_DESC.value,
            filters = if (topRated) TmdbCollectionFilters(voteCountGte = 200) else TmdbCollectionFilters()
        )
        val loaded = tmdbCollections.resolve(source, page, language)
        val visible = parental.filter(loaded.items, limits()) { it.toRef() }
        FolderPage(shownTitles(visible, CustomPosterScreens.COLLECTIONS), loaded.hasMore)
    }

    // --- Home's built-in rows and the episode menu (Apple TV parity) ---

    /** Whether the open profile's Home may show personal rows (the Android TV's `personalRowsAllowed`). */
    private fun personalRowsAllowed(): Boolean =
        HomeChartMemory.personalRowsAllowed(isKidsProfile, limits().rules?.approvedTitlesOnly == true)

    /** [items] as a personal row may show them on the open profile's Home (the Android TV's `personalRowItems`). */
    private fun <T> personalRowItems(items: List<T>, ids: (T) -> List<String>): List<T> {
        val rules = limits().rules
        return HomeChartMemory.personalRowItems(items, isKidsProfile, rules?.approvedTitlesOnly == true) { rules?.isApproved(ids(it)) == true }
    }

    /**
     * Home's built-in Watchlist row (the Android TV's `builtin_watchlist`, #815): the profile's
     * watchlist, movies and shows, most recently added first, at most 40: Trakt's while connected,
     * else MDBList's, else the website's. None on a Simple profile (its Home has its own) or a
     * kids Home outside "approved titles only", or when the profile's Home layout hides the row
     * (#1683). Fails quietly: none.
     */
    fun homeWatchlist(completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        if (isSimpleProfile || !personalRowsAllowed() || homeRowHidden(DeviceHomeRows.WATCHLIST)) return@run emptyList()
        personalRowItems(watchlistTitles(moviesOnly = false, max = HOME_WATCHLIST_MAX, quiet = true)) { listOf(it.id) }
    }

    /**
     * Home's built-in New episodes row (the Android TV's `builtin_new_episodes`): the Next Up
     * card of each followed show whose episode came out in the last week ([NewEpisodes]), newest
     * first. Read from Continue Watching, so it asks nothing. None where [homeWatchlist] has none.
     */
    fun recentlyAiredEpisodes(): List<ProgressSummary> {
        if (isSimpleProfile || !personalRowsAllowed() || homeRowHidden(DeviceHomeRows.NEW_EPISODES)) return emptyList()
        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        val cards = continueWatching().map { NewEpisodes.Candidate(it, it.contentId, it.airDate, it.upNext, it.shuffle, it.upcoming) }
        return personalRowItems(NewEpisodes.pick(cards, today)) { listOf(it.contentId) }
    }

    /** When a New episodes card's episode aired ([airDate], `yyyy-MM-dd`): a [NewEpisodeAirDay]. */
    fun recentEpisodeAirDay(airDate: String?): Int = when (NewEpisodes.airDay(airDate, Clock.System.todayIn(TimeZone.currentSystemDefault()))) {
        NewEpisodes.AirDay.Today -> NewEpisodeAirDay.TODAY
        NewEpisodes.AirDay.Yesterday -> NewEpisodeAirDay.YESTERDAY
        is NewEpisodes.AirDay.Weekday -> NewEpisodeAirDay.WEEKDAY
        null -> NewEpisodeAirDay.UNKNOWN
    }

    private fun chartMemory(): HomeChartMemory =
        HomeChartMemory.decode(files.read(DeviceProfile.folderOf(currentSlot) + HOME_CHARTS_FILE), bestMatchOwner(currentSlot))

    private fun chartKey(catalog: CatalogSummary) = DeviceHomeRows.addonRowKey(catalog.addonId, catalog.type, catalog.id)

    /**
     * Whether Home shows [catalog]'s row as a Top 10 chart: its first ten titles, each with its
     * place beside it, as the Android TV's chart rows (#815). Chosen per profile on this device
     * ([setChartRow]), as the Android TV keeps it: the layout sync doesn't carry it. Never on a
     * kids Home outside "approved titles only".
     */
    fun isChartRow(catalog: CatalogSummary): Boolean = personalRowsAllowed() && chartKey(catalog) in chartMemory().keys

    /** Whether Home can show charts at all on the open profile, for the row's menu. */
    val canChartRows: Boolean get() = !isSimpleProfile && personalRowsAllowed()

    /** Shows [catalog]'s row on Home as a Top 10 chart ([chart]) or as a plain row again. */
    fun setChartRow(catalog: CatalogSummary, chart: Boolean) {
        val memory = chartMemory().with(chartKey(catalog), chart)
        files.write(DeviceProfile.folderOf(currentSlot) + HOME_CHARTS_FILE, HomeChartMemory.encode(memory, bestMatchOwner(currentSlot)))
    }

    private val episodeRatingsClient by lazy {
        EpisodeRatingsClient(http, buildSetting("FetchImdbRatingsBaseUrl"), buildSetting("FetchSeriesGraphBaseUrl"), now)
    }

    /** The app's Info.plist value [key] (from the build), blank or unset as null. */
    private fun buildSetting(key: String): String? =
        (NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("$") }

    /** Whether this build can show episodes' IMDb ratings at all (the services' addresses came with it). */
    val episodeRatingsAvailable: Boolean get() = episodeRatingsClient.available

    /**
     * Show [contentId]'s episodes' IMDb ratings, for its page's Ratings section, as the Android
     * TV's `EpisodeRatingsSection`: by season and episode, specials left out, within the
     * profile's synced "Episode ratings" choice (none, or only watched episodes'). Empty when
     * the build has no ratings service, the page wasn't opened through [meta], or none is known.
     */
    fun episodeRatings(contentId: String, completion: (List<EpisodeRatingSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val meta = metas[contentId] ?: return@run emptyList()
        val visibility = layout().detailRatings
        if (!visibility.showEpisodeRatings || !episodeRatingsClient.available || ServerItemRef.isServerId(contentId)) return@run emptyList()
        val imdb = imdbOf(contentId)
        var ratings = if (imdb != null) episodeRatingsClient.ratings(imdb, null) else emptyMap()
        if (ratings.isEmpty()) {
            val tmdb = readQuietly { tmdbIdOf(contentId, meta.rawType) }
            if (tmdb != null) ratings = episodeRatingsClient.ratings(null, tmdb)
        }
        val watched = progress.watched.toSet()
        val episodeIds = meta.videos.mapNotNull { v -> v.season?.let { s -> v.episode?.let { e -> (s to e) to v.id } } }.toMap()
        ratings.filterKeys { (season, _) -> season > 0 }
            .filter { (key, _) -> visibility.showEpisodeRating(isWatched = episodeIds[key]?.let { it in watched } == true) }
            .entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .map { (key, value) ->
                EpisodeRatingSummary(key.first, key.second, value, formatFixed(value, 1),
                    EpisodeRatingsClient.chipColor(value), EpisodeRatingsClient.chipTextColor(value))
            }
    }

    /**
     * Trakt's most liked comments on one episode of show [id], as the Android TV's "Open episode
     * comments"; none with the profile's "Show comments" off or for a show without an IMDb id.
     */
    fun traktEpisodeComments(id: String, season: Int, episode: Int, completion: (List<TraktCommentSummary>?, String?) -> Unit): FetchRequest =
        run(completion) {
            if (!layout().showMetaComments) return@run emptyList()
            val imdb = imdbOf(id)?.takeIf { trakt.available } ?: return@run emptyList()
            trakt.client.episodeComments(null, imdb, season, episode).map {
                TraktCommentSummary(it.author, it.text, it.spoiler, it.review, it.likes, it.rating ?: 0, it.createdAt?.take(10))
            }
        }

    // --- Internals ---

    private fun update(file: ProgressFile) {
        if (file == progress) return
        progress = file
        progressStore.save(file)
    }

    private fun find(catalog: CatalogSummary): Pair<Addon, CatalogDescriptor> {
        val addon = installed[catalog.addonId] ?: error("That addon isn't installed")
        val descriptor = addon.catalogs.firstOrNull { it.apiType == catalog.type && it.id == catalog.id }
            ?: error("${addon.displayName} no longer has the catalog ${catalog.name}")
        return addon to descriptor
    }

    private fun browsable(): List<Pair<Addon, CatalogDescriptor>> = installed.values.flatMap { addon ->
        addon.catalogs
            .filter { !it.isSearchOnlyCatalog() && it.requiredBrowseExtraArgs() != null }
            .filter { !it.hasExplicitShowInHome || it.showInHome }
            .map { addon to it }
    }

    /**
     * Loads [catalogs] at once, each cut off after [ROW_TIMEOUT_MS]; rows that came back empty are
     * dropped. Each is named as the profile has it, as the Android TV's catalog rows are: the
     * name it gave the row ([titles]) else the catalog's, with its type and its addon's name as
     * the profile shows them (in [search], the addon's name stays in the title, as before), and
     * its titles as [screen] shows them ([shownTitles]).
     */
    private suspend fun rows(
        catalogs: List<Pair<Addon, CatalogDescriptor>>,
        titles: Map<Pair<Addon, CatalogDescriptor>, String?> = emptyMap(),
        screen: String,
        layout: SyncedLayoutSettings = layout(),
        search: Boolean = false,
        load: suspend (Addon, CatalogDescriptor) -> List<com.fetch.tv.domain.model.MetaPreview>
    ): List<CatalogRow> = coroutineScope {
        val limits = limits()
        catalogs.map { (addon, descriptor) ->
            async {
                val items = try {
                    withTimeoutOrNull(ROW_TIMEOUT_MS) { load(addon, descriptor) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }.let { parental.filter(it, limits) { item -> item.toRef() } }
                val shownItems = shownTitles(items, screen, layout)
                noteOrigin(addon.id, shownItems)
                if (shownItems.isEmpty()) null
                else CatalogRow(
                    descriptor.toSummary(addon.id),
                    titles[addon to descriptor]
                        ?: if (search) "${descriptor.name} · ${addon.displayName}" else descriptor.name.replaceFirstChar { it.uppercase() },
                    shownItems,
                    typeLabel = if (layout.catalogTypeSuffix) catalogTypeLabel(descriptor.apiType) else null,
                    addonName = addon.displayName.takeIf { layout.catalogAddonName && !search },
                )
            }
        }.awaitAll().filterNotNull()
    }

    private val subtitleHttp: HttpTransport = http

    /**
     * The lines of the subtitle file at [url] (SRT, WebVTT or ASS), for the player's Sync Line,
     * read by the Android TV's parser (shared [PlayerSubtitleCueParser]). Fails when the file
     * can't be fetched or has no lines.
     */
    fun subtitleLines(url: String, completion: (List<SubtitleLineSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val response = withTimeoutOrNull(SUBTITLE_LINES_TIMEOUT_MS) { subtitleHttp.execute(HttpRequest.get(url)) }
            ?: error(SUBTITLE_LINES_FAILED)
        if (!response.isSuccessful) error(SUBTITLE_LINES_FAILED)
        PlayerSubtitleCueParser.parseFromText(response.body, url).ifEmpty { error(SUBTITLE_LINES_NONE) }.map { it.toSummary() }
    }

    /**
     * Auto Sync for the addon subtitle at [url], compared in mpv with a text track inside the video
     * ([AutoSyncs.referenceTrack]). [offered] are the addons' subtitles for this video, the others
     * in its language tried when it matches nothing. [thorough] waits for two timings that agree;
     * a correction within [toleranceMs] isn't made. Fails when the file can't be read.
     */
    fun autoSync(
        url: String, offered: List<AddonSubtitleSummary>, thorough: Boolean, toleranceMs: Int,
        completion: (AutoSyncSession?, String?) -> Unit
    ): FetchRequest = run(completion) {
        val target = autoSyncCandidate(url) ?: error(AUTO_SYNC_UNSUPPORTED)
        val others = AutoSyncs.alternatives(offered.firstOrNull { it.url == url }, offered)
        val session = AutoSyncLiveRun(target, thorough, {
            coroutineScope { others.map { other -> async { autoSyncCandidate(other.url) } }.awaitAll().filterNotNull() }
        })
        AutoSyncSession(session, toleranceMs) { block, answer ->
            FetchRequest(scope.launch { answer(attempt { block() }) })
        }
    }

    /** [block]'s answer, or null when it fails. */
    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun autoSyncCandidate(url: String): AutoSyncCandidate? = attempt {
        val response = withTimeoutOrNull(SUBTITLE_LINES_TIMEOUT_MS) { subtitleHttp.execute(HttpRequest.get(url)) }
        val raw = response?.takeIf { it.isSuccessful }?.body ?: return@attempt null
        CueParser.parse(raw).takeIf { it.isNotEmpty() }?.let { AutoSyncCandidate(url, raw, it) }
    }

    private fun <T : Any> run(completion: (T?, String?) -> Unit, block: suspend () -> T): FetchRequest =
        FetchRequest(scope.launch {
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                completion(null, e.message ?: "Something went wrong")
                return@launch
            }
            completion(result, null)
        })

    internal companion object {
        const val ROW_TIMEOUT_MS = 15_000L

        /** How long a badge pack may take to arrive, and why one wasn't added. */
        const val BADGE_IMPORT_TIMEOUT_MS = 20_000L
        const val BADGE_PACKS_FULL = "You can add up to 3 badge packs."
        const val BADGE_PACK_TOO_LARGE = "This badge pack is too large to sync."
        const val BADGE_PACK_UNREADABLE = "Couldn’t read a badge pack at that address."

        /** How long after a pick from the list "Prefer this next time?" still makes sense, as on the Android TV. */
        const val PREFER_NEXT_TIME_MAX_AGE_MS = 3 * 60_000L

        /** How long Sync Line waits for a subtitle file, and why it has no lines, in the Android TV's words. */
        const val SUBTITLE_LINES_TIMEOUT_MS = 25_000L
        const val AUTO_SYNC_UNSUPPORTED = "Sync failed: Auto Sync doesn’t support this subtitle format."
        const val SUBTITLE_LINES_FAILED = "Failed to load subtitle lines."
        const val SUBTITLE_LINES_NONE = "No subtitle lines were found in this file."

        /** Why a Stremio import stopped before writing anything, in the Android TV's words. */
        const val STREMIO_NETWORK = "Couldn’t reach Stremio. Check your connection and try again."
        const val STREMIO_EXPIRED = "The code wasn’t approved in time. Try again for a new one."
        const val STREMIO_PROFILE_CHANGED =
            "The profile changed before the code was approved, so nothing was imported. Switch back and try again."

        /** A Library list titles can't be taken off from here. */
        const val LIBRARY_LIST_FIXED = "This list can't be changed from here"

        /** How long Search waits for the profile's lists, for "In my library". */
        const val LIBRARY_KEYS_TIMEOUT_MS = 8_000L

        /** This Apple TV's IntroDB server and API key, in the Keychain (device-wide, as on the Android TV). */
        const val INTRODB_SERVER_SECRET = "introdb.server"
        const val INTRODB_API_KEY_SECRET = "introdb.apiKey"

        /** How long a title page or Home waits for TMDB's details before showing the addon's. */
        const val TMDB_ENRICH_TIMEOUT_MS = 6_000L

        /** Continue Watching cards looked up on TMDB at once, newest first. */
        const val CW_ENRICH_MAX = 20

        /** [meta]'s error for a title the open profile may not see. */
        /** The collections editor's message for a profile the Fetch website doesn't have. */
        const val COLLECTIONS_NOT_PAIRED = "Your collections live on the Fetch website: pair this Apple TV to edit them."

        /** Home rows' message for a profile the Fetch website doesn't have. */
        /** Home's built-in rows: each one's name and what it holds, as the Android TV says them. */
        val BUILT_IN_ROW_NAMES = mapOf(
            DeviceHomeRows.LIVE_NOW to ("Live now" to "Built-in row: sports on now on your Live TV channels, from their guides. Shows only while a game is on"),
            DeviceHomeRows.WATCHLIST to ("Watchlist" to "Built-in row: your watchlist, most recently added first"),
            DeviceHomeRows.NEW_EPISODES to ("New episodes" to "Built-in row: episodes of shows you follow that came out in the last 7 days and you haven't watched"),
        )
        const val HOME_ROWS_NOT_PAIRED = "Home's rows are kept on the Fetch website: pair this Apple TV to choose them."

        /** Saves of an edit tried when other devices keep saving the collections meanwhile. */
        const val COLLECTION_SAVE_ATTEMPTS = 3

        const val COLLECTION_ADDON_MISSING =
            "This catalog's addon isn't installed. Install it from Addons, or remove this source from the folder."

        /** TMDB lookups the calendar of a profile without the website makes at once. */
        private const val CALENDAR_LOOKUPS = 6
        private const val CALENDAR_CACHE_MS = 60 * 60_000L

        /** Shown where the calendar would be, for a profile the Fetch website doesn't have (and no TMDB key). */
        const val CALENDAR_NOT_PAIRED = "Your calendar lives on the Fetch website"

        const val NOT_ON_PROFILE = "This title isn't available on this profile."

        /** The [CatalogSummary.addonId] of a media server library's row: its id is `<account>|<library>`. */
        const val SERVER_CATALOG = "mediaserver"

        /** Where a profile's Live TV choices are kept, in its folder. */
        const val LIVE_TV_FILE = DeviceAccount.LIVE_TV

        /** A channel's meta, for its programmes, is read again after this. */
        /** A recording plays as a movie does, as on the Android TV. */
        const val RECORDING_TYPE = "movie"
        const val XMLTV_TTL_MS = 6 * 60 * 60 * 1000L
        const val XMLTV_RETRY_MS = 5 * 60 * 1000L
        const val XMLTV_KEEP_BEHIND_MS = 60 * 60 * 1000L
        const val XMLTV_KEEP_AHEAD_MS = 26 * 60 * 60 * 1000L
        const val XMLTV_TIMEOUT_MS = 90_000L
        /** The largest guide file fetched, and the most text one unpacks to; it is read as it comes, never held. */
        const val XMLTV_MAX_DOWNLOAD = 128L * 1024 * 1024
        const val XMLTV_MAX_TEXT = 1024L * 1024 * 1024

        /** Whether [url] can be a guide address: an http(s) link, as the Android TV accepts. */
        fun isValidXmltvUrl(url: String): Boolean {
            val value = url.trim()
            return (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) &&
                value.length in 12..2048 && value.none { it.isWhitespace() }
        }

        const val LIVE_META_TTL_MS = 30 * 60 * 1000L
        const val LIVE_META_TIMEOUT_MS = 10_000L

        const val LIVE_SOURCE_GONE = "This source is no longer available."
        const val LIVE_SERVER_PREFIX = "server:"
        /** A channel's last stream is tried first for this long after it played. */
        const val LIVE_LINK_HOURS = (LiveStreamMemory.MAX_AGE_MS / 3_600_000).toInt()
        /** What a server channel is opened as, as on the Android TV. */
        const val LIVE_TYPE = "tv"
        const val LIVE_SERVER_GUIDE_MS = 6 * 60 * 60 * 1000L

        /** The most server channels one guide read asks for at once. */
        const val LIVE_SERVER_GUIDE_BATCH = 100
        /** Live now, as the Android TV's: how long a look is kept, the longest a source may take, and what it may ask. */
        const val LIVE_NOW_TTL_MS = 3 * 60 * 1000L
        const val LIVE_NOW_SOURCE_TIMEOUT_MS = 20_000L
        const val LIVE_NOW_MAX_LOOKUPS = 40
        const val LIVE_NOW_MAX_SPORTS_GENRES = 4
        const val LIVE_NOW_SERVER_READS = 10

        /** The [CatalogSummary.addonId] of a filter row's row: its id is the row's. */
        const val FILTER_CATALOG = "filterrow"

        /** Where a profile's filter rows are kept, in its folder. */
        const val FILTER_ROWS_FILE = DeviceAccount.FILTER_ROWS

        /** Titles in a filter row on Home, as many as a server's Recently added. */
        const val FILTER_ROW_SIZE = 30

        /** Shown where a filter row's library or catalog is gone (the Android TV's words). */
        const val FILTER_ROW_GONE = "This row’s source is no longer available."

        /** Resume points read from each media server, as on the desktop. */
        const val SERVER_RESUME_LIMIT = 30

        /** Titles per page of a media server library. */
        const val SERVER_PAGE = 50

        /** "Because you watched" rows: the last title finished, then the one before. */
        const val SUGGESTION_ROWS = 2

        /** How long TMDB or Trakt have to answer for the card that ends a movie. */
        const val POST_PLAY_LOOKUP_MS = 10_000L

        /** How long each title's addon has to fill it in for the card. */
        const val POST_PLAY_META_MS = 8_000L

        /** How many titles are filled in for the card: more than it shows, since some turn out watched. */
        const val POST_PLAY_POOL = 8

        /** The profile's hidden titles, on this device, for a profile the website doesn't have. */
        const val HIDDEN_TITLES_FILE = "hidden-titles.json"
        /** Home's filter, on this device, for a profile the website doesn't have. */
        const val HOME_FILTER_FILE = "home-filter.txt"
        const val QUEUE_FILE = "episode-queue.json"
        /** The Best match kept per video (the Android TV's Best match cache), for Ready tonight. */
        const val BEST_MATCH_FILE = "best-match.json"
        /** Reused links and binge groups, per profile (`StreamLinkMemory`). */
        const val LINK_MEMORY_FILE = "stream-links.json"
        /** The most titles a Simple Home's Watchlist row shows. */
        const val SIMPLE_WATCHLIST_MAX = 40
        /** Focus resting on a card this long starts the hero's trailer lookup (Android waits for scrolling to stop). */
        const val HERO_TRAILER_SETTLE_MS = 1_200L
        /** The Android TV's `POST_PLAY_RECOMMENDATION_TRAILER_COUNTDOWN_SECONDS`. */
        const val POST_PLAY_TRAILER_DELAY_MS = 5_000L
        const val DISCOVER_FILE = "discover.json"
        const val HOME_CHARTS_FILE = "home_charts.json"
        /** The most titles Home's built-in Watchlist row shows (the Android TV's `HOME_WATCHLIST_MAX_ITEMS`). */
        const val HOME_WATCHLIST_MAX = 40
        const val AMBIENT_FILE = "ambient.json"
        const val MDBLIST_HIDDEN_FILE = "mdblist_hidden_lists.json"

        private const val CACHED_CHIP = "Cached"
        /** The Best match preview's notes when the ranking doesn't pick the file (the Android TV's strings). */
        private const val BEST_MATCH_REUSED_LINK = "Plays your last link"
        private const val BEST_MATCH_BINGE_GROUP = "Same release as last episode"

        /** How long a media server has to say what is played, as its title's page opens. */
        private const val SERVER_STATE_MS = 5_000L

        /** AniList's and MyAnimeList's keys in the outbox. */
        private const val ANILIST = "anilist"
        private const val MAL = "mal"

        /** At most this many shows have their Trakt episodes put in the addon's numbering per read. */
        private const val TRAKT_REMAP_SHOWS = 20

        /** How often a show's episode list is looked up again for Next Up, as on the desktop. */
        const val AIRING_RECHECK_MS = 6 * 60 * 60 * 1000L

        const val MAX_LOAD_ATTEMPTS = 3

        /** How often the open profile's Trakt, Simkl and MDBList are read again, unless asked for at once. */
        const val TRACKER_PULL_INTERVAL_MS = 5 * 60 * 1000L

        /** Lists read for Home and the detail page's list menu, in the profile's own order. */
        const val MAX_TRAKT_LISTS = 20

        /** As many of the profile's MDBList lists as Home shows rows for. */
        const val MAX_MDBLIST_LISTS = 20

        /** How soon a watchlist and lists read that failed is tried again. */
        const val SHELF_RETRY_MS = 60 * 1000L

        const val NO_IMDB = "Trakt only knows titles with an IMDb id"
        const val SIMKL_NO_IMDB = "Simkl's lists here take titles with an IMDb id"
        const val TRAKT_UNKNOWN_TITLE = "Trakt doesn't know this title"
        const val MDBLIST_UNKNOWN_TITLE = "MDBList doesn't know this title"
        const val MDBLIST_NO_IMDB = "MDBList lists here take titles with an IMDb id"
        /** The catalog extra an addon narrows to one genre by. */
        const val GENRE_EXTRA = "genre"

        /** The types Discover browses through TMDB when it can. */
        val DISCOVER_TMDB_TYPES = listOf("movie", "series")

        /** How long Discover waits for TMDB's genres before using the addons' catalogs instead. */
        const val DISCOVER_GENRES_TIMEOUT_MS = 5_000L

        /** Below this many titles a Discover page reads on, at most [DISCOVER_FILL_ROUNDS] pages. */
        const val DISCOVER_MIN_RESULTS = 12
        const val DISCOVER_FILL_ROUNDS = 3

        /** TMDB-to-IMDb lookups at once for a Discover page. */
        const val DISCOVER_LOOKUPS = 6

        const val STATS_HISTORY_UNREADABLE = "Couldn’t read your watch history."

        /** TMDB lookups for stats worked out here, at once. */
        const val STATS_LOOKUPS_AT_ONCE = 8

        const val LISTS_NOT_EDITABLE = "These lists can't be changed here"
        const val FETCH_NO_ID = "The Fetch website can't keep this title in a list: it has no id the website knows"
        const val LIST_GONE = "This list is no longer there. Open Library again to see your lists."

        /** As many of the profile's website lists as the title page offers. */
        const val MAX_WEBSITE_LISTS = 50
        const val IMPORT_PROFILE_CHANGED = "Another profile was opened before the import finished. Try it again from that profile."
        const val ANILIST_REFUSED = "AniList didn't accept that token. Copy all of it from AniList's page and try again."
    }
}

/** What an AniList or MyAnimeList import took in: [added] watched marks new here, of [total] the list stands for. */
class AnimeImportSummary(val added: Int, val total: Int)

/** Defaults the app starts from. */
object FetchDefaults {
    /** Cinemeta, which the app installs when nothing is installed yet. */
    val cinemetaManifest: String = "https://v3-cinemeta.strem.io/manifest.json"
}

internal fun Meta.toDetail(watched: Set<String>, fromTmdb: Boolean = false, tmdbRating: Double? = null): MetaDetail {
    val episodes = videos.filter { it.season != null && it.episode != null }
    val seasons = episodes.groupBy { it.season!! }
        .toList()
        // Specials (season 0) after the real seasons.
        .sortedWith(compareBy({ it.first == 0 }, { it.first }))
        .map { (number, list) ->
            SeasonSummary(
                number = number,
                name = if (number == 0) "Specials" else "Season $number",
                episodes = list.sortedBy { it.episode }.map { v ->
                    EpisodeSummary(
                        id = v.id,
                        season = number,
                        episode = v.episode!!,
                        title = v.title.ifBlank { "Episode ${v.episode}" },
                        overview = v.overview,
                        thumbnail = v.thumbnail,
                        released = v.released?.take(10),
                        watched = v.id in watched
                    )
                }
            )
        }
    return MetaDetail(
        id = id,
        type = rawType,
        name = name,
        poster = poster,
        background = background,
        logo = logo,
        overview = description,
        releaseInfo = releaseInfo,
        runtime = runtime,
        genres = genres,
        imdbRating = imdbRating?.let { com.fetch.tv.core.util.formatFixed(it.toDouble(), 1) },
        seasons = seasons,
        watched = seasons.isEmpty() && id in watched,
        imdbId = (imdbId ?: id).takeIf { it.startsWith("tt") },
        trailerIds = trailerYtIds.filter(YouTubeTrailers::isVideoId).distinct(),
        cast = castSummaries(),
        ageRating = ageRating?.trim()?.takeIf { it.isNotEmpty() },
        released = released?.trim()?.takeIf { it.isNotEmpty() },
        studios = productionCompanies.map { it.name }.filter { it.isNotBlank() }.distinct(),
        networks = networks.map { it.name }.filter { it.isNotBlank() }.distinct(),
        fromTmdb = fromTmdb,
        tmdbRating = tmdbRating?.let { com.fetch.tv.core.util.formatFixed(it, 1) }
    )
}

/**
 * The people on a title's page, as the Android TV lists them: its directors and writers, then
 * its cast (with their characters and photos when the addon gave them, else by name).
 * [Meta.castMembers] holds the addon's detailed directors and writers too (their role as the
 * character): those give the crew entries their photos and TMDB ids, and aren't listed again
 * as cast; a name in [Meta.cast] the detailed list lacks is still listed.
 */
internal fun Meta.castSummaries(): List<CastSummary> {
    fun crewRecord(member: MetaCastMember): Boolean =
        (member.character == "Director" || member.character == "Writer") && (member.name in director || member.name in writer || member.name !in cast)
    val detailedCrew = castMembers.filter(::crewRecord)
    fun crewEntry(name: String, job: String): CastSummary {
        val detail = detailedCrew.firstOrNull { it.name == name && it.character == job }
        return CastSummary(name, null, detail?.photo, detail?.tmdbId ?: 0, job)
    }
    val crew = director.map { crewEntry(it, "Director") } + writer.map { crewEntry(it, "Writer") }
    val detailedActors = castMembers.filterNot(::crewRecord)
        .map { CastSummary(it.name, it.character?.takeIf { c -> c.isNotBlank() }, it.photo, it.tmdbId ?: 0, null) }
    val named = detailedActors.mapTo(HashSet()) { it.name }
    val actors = detailedActors + cast.filter { it !in named }.map { CastSummary(it, null, null, 0, null) }
    val seen = HashSet<String>()
    return (crew + actors).filter { it.name.isNotBlank() && seen.add("${it.job}|${it.name}") }.take(MAX_CAST)
}

private const val MAX_CAST = 30

/** The link Fetch's player opens for this stream: a plain http(s) URL; null for anything else. */
internal fun Stream.playableUrl(): String? = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

internal fun Stream.toSummary(badgeFilters: List<CompiledStreamBadgeFilter> = emptyList(), addonId: String? = null): StreamSummary {
    val playable = playableUrl()
    val descriptor = StreamTitleParser.parse(this)
    val reason = when {
        playable != null -> null
        infoHash != null -> "Torrent: needs a debrid addon"
        externalUrl != null -> "Opens outside Fetch"
        ytId != null -> "YouTube"
        else -> "No link"
    }
    return StreamSummary(
        addonName = addonName,
        name = name?.trim().orEmpty().ifEmpty { addonName },
        detail = listOfNotNull(title, description).joinToString("\n").trim(),
        url = playable,
        unplayableReason = reason,
        chips = chipsFor(descriptor),
        badges = badgesFor(this, badgeFilters),
        sizeBadge = streamSizeBadgeLabel(behaviorHints?.videoSize),
        addonLogo = addonLogo?.takeIf { it.isNotBlank() },
        audioDelayMs = behaviorHints?.audioDelayMs ?: 0,
        stream = this,
        addonId = addonId,
        specLabels = specLabelsFor(descriptor)
    )
}

internal fun ProgressEntry.toProgressSummary(
    shuffle: Boolean = false,
    shufflePick: Boolean = false,
    upcoming: Boolean = false,
    thumbnail: String? = null,
    customPoster: String? = null,
    art: TmdbEnrichment.CardArt? = null,
): ProgressSummary {
    val tag = episodeTag(season, episode)
    val left = remainingLabel(this)
    val label = when {
        upNext -> listOfNotNull("Next Up", tag).joinToString(" · ")
        else -> listOfNotNull(tag, left).joinToString(" · ")
    }
    return ProgressSummary(
        contentId = contentId,
        contentType = contentType,
        name = art?.name ?: name,
        poster = customPoster ?: art?.poster ?: poster,
        background = art?.backdrop ?: backdrop,
        videoId = videoId,
        season = season ?: 0,
        episode = episode ?: 0,
        episodeTitle = art?.episodeTitle ?: episodeTitle,
        upNext = upNext,
        label = label,
        fraction = if (durationMs > 0) (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0)
        else (remotePercent?.toDouble() ?: 0.0) / 100.0,
        shuffle = shuffle,
        shufflePick = shufflePick,
        upcoming = upcoming,
        airDate = airDate?.take(10)?.takeIf { upNext },
        thumbnail = (art?.thumbnail ?: thumbnail)?.takeIf { it.isNotBlank() && season != null },
        logo = (art?.logo ?: logo)?.takeIf { it.isNotBlank() },
        posterFallback = (art?.poster ?: poster)?.takeIf { customPoster != null },
    )
}

/** A media server's resume point as a Continue Watching entry, as the desktop's `ServersState.resume` makes it. */
internal fun ServerResume.toProgressEntry(source: String): ProgressEntry {
    val episodeId = if (season != null && episode != null) "$imdbId:$season:$episode" else null
    return ProgressEntry(
        contentId = imdbId,
        contentType = type,
        name = name,
        poster = poster,
        backdrop = backdrop,
        videoId = episodeId ?: imdbId,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        positionMs = positionMs,
        durationMs = durationMs,
        lastWatched = lastPlayedEpochMs,
        source = source
    )
}

/** The profile's theme on this Apple TV, beside its other files. */
internal const val THEME_FILE = "theme.json"
/** The tracks chosen in the player, by title ([RememberedTrackStore]), in each profile's folder. */
internal const val TRACK_MEMORY_FILE = "track-memory.json"

@Serializable
private data class StoredTheme(val theme: String, val custom: String? = null)

/** A manifest that takes longer than this counts as not answering in Check everything. */
private const val SOURCE_CHECK_TIMEOUT_MS = 10_000L

/** How often the app asks whether a helper has joined or changed something, in seconds. */
private const val HELP_MIN_POLL_SEC = 3
private const val HELP_MAX_POLL_SEC = 60

const val TRACKER_CHECK_OK = "ok"
const val TRACKER_CHECK_SIGNED_OUT = "signedOut"
const val TRACKER_CHECK_UNREACHABLE = "unreachable"

/** Shown, translated, when Custom colours fail the contrast check (the Android TV's words). */
const val CUSTOM_THEME_LOW_CONTRAST = "Text would be hard to read on these colors. Pick colors closer in brightness to save."

/** The Custom editor's swatches, as on the Android TV. */
private val THEME_SWATCHES = listOf(0xFF6B6B, 0xFFB37A, 0xFFD45C, 0x22D37C, 0x4DE3FF, 0x3185F5, 0xB75AFF, 0xEC70A9, 0xFFFFFF)
