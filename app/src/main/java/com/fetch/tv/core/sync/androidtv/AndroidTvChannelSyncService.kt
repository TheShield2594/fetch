package com.fetch.tv.core.sync.androidtv

import android.content.Context
import android.util.Log
import com.fetch.tv.core.lifecycle.AppForeground
import com.fetch.tv.core.poster.CustomPosterScreen
import com.fetch.tv.core.poster.patternForScreen
import com.fetch.tv.core.poster.withCustomPosterArt
import com.fetch.tv.core.profile.LauncherExposureGate
import com.fetch.tv.core.recommendations.TvRecommendationManager
import com.fetch.tv.core.recommendations.watchNextId
import com.fetch.tv.data.local.CachedInProgressItem
import com.fetch.tv.data.local.CachedNextUpItem
import com.fetch.tv.data.local.hides
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.core.tracking.isNextUpWithinContinueWatchingWindow
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.repository.WatchProgressRepository
import com.fetch.tv.ui.screens.home.ContinueWatchingItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

private const val TAG = "TvChannelSync"
private const val DEBOUNCE_MS = 2_000L

/**
 * Keeps the Android TV "Continue Watching" preview channel in sync with the app's
 * CW enrichment cache. Uses the same enriched data that the in-app Continue Watching
 * section displays, respecting user settings (days cap, show unaired, etc.).
 *
 * Items are sourced from [ContinueWatchingEnrichmentCache] which is populated by the
 * HomeViewModel CW pipeline. This ensures the launcher channel shows the same items
 * the user sees in the app UI.
 *
 * Before publishing new programs, all stale programs are removed first to avoid
 * the launcher showing outdated tiles while new ones are being inserted.
 */
@Singleton
class AndroidTvChannelSyncService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: AndroidTvChannelManager,
    private val cwEnrichmentCache: ContinueWatchingEnrichmentCache,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val tvRecommendationManager: TvRecommendationManager,
    private val launcherExposureGate: LauncherExposureGate,
    private val profileManager: com.fetch.tv.core.profile.ProfileManager,
    private val watchProgressRepository: WatchProgressRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // The launcher channel is only visible while the app is in the background. Reconciling on
    // every in-playback cache bump (~10s) thrashes the TvProvider and stops launchers like
    // Projectivy from repainting. We instead reconcile once when the app goes to background
    // (user returns to the launcher); see [start]. Read from [AppForeground] rather than told by
    // the activity, so MainActivity doesn't have to build this service before its first frame.
    private val appInForeground: Boolean
        get() = AppForeground.isForeground.value

    @OptIn(FlowPreview::class)
    fun start() {
        // Also on non-leanback devices: an install that was moved between devices by backup
        // could carry the old persisted job.
        TvChannelRefreshJobService.cancelPeriodic(context)
        if (!manager.isSupported()) {
            Log.d(TAG, "Non-leanback device; channel sync skipped")
            return
        }

        scope.launch {
            // On going to the background, reconcile once so the channel reflects the latest
            // watch progress as the launcher regains the foreground. The first value is the
            // starting state, not a change.
            AppForeground.isForeground
                .drop(1)
                .filter { foreground -> !foreground }
                .collect { reconcileFromCache() }
        }

        scope.launch {
            // Observe cache snapshot updates and settings changes to trigger reconciliation.
            // snapshotVersion bumps every time the CW pipeline writes new data to disk cache.
            // We drop the initial value (0) to avoid reconciling with stale disk cache before
            // the pipeline has had a chance to produce fresh data.
            combine(
                cwEnrichmentCache.snapshotVersion
                    .dropWhile { it == 0 },
                traktSettingsDataStore.continueWatchingDaysCap,
                traktSettingsDataStore.nextUpDismissals,
                layoutPreferenceDataStore.useEpisodeThumbnailsInCw
            ) { _, daysCap, dismissed, useEpisodeThumbnails ->
                ChannelSettingsSnapshot(daysCap, dismissed, useEpisodeThumbnails)
            }
                .debounce(DEBOUNCE_MS)
                .collect { settings ->
                    // Skip while the app is foregrounded — the launcher channel isn't visible
                    // then, and reconciling on every ~10s in-playback cache bump thrashes the
                    // provider (and stops launchers like Projectivy from repainting). The
                    // background transition (the AppForeground observer in start) covers it.
                    if (appInForeground) return@collect
                    reconcileFromCache(settings)
                }
        }

        scope.launch {
            // A PIN or parental limit can arrive with no cache or settings change (a website sync
            // while Fetch is in the background), so the exposure policy triggers its own
            // reconcile: that clears the rows when it turns to "don't show", and restores them
            // when it turns back. The first value is the starting state, not a change.
            launcherExposureGate.exposureChanges
                .drop(1)
                .collect {
                    if (appInForeground) return@collect
                    reconcileFromCache()
                }
        }
    }

    /**
     * Reads the CW enrichment cache and reconciles the launcher channel.
     * Called both from the live observer and from [TvChannelRefreshJobService].
     */
    suspend fun reconcileFromCache(settings: ChannelSettingsSnapshot? = null) {
        // The channel and Watch Next are on the launcher for anyone holding the remote, outside
        // every profile lock. With a PIN on the active profile, or parental limits on any profile,
        // clear them instead of publishing that profile's history.
        if (!launcherExposureGate.mayExposeActiveProfile()) {
            Log.d(TAG, "Active profile is locked or the TV has restricted profiles; clearing launcher rows")
            manager.reconcile(emptyList())
            runSuspendCatching { tvRecommendationManager.updateWatchNext(emptyList()) }
            return
        }
        val resolvedSettings = settings ?: run {
            val daysCap = traktSettingsDataStore.continueWatchingDaysCap.first()
            val dismissed = traktSettingsDataStore.nextUpDismissals.first()
            val useEpisodeThumbnails = layoutPreferenceDataStore.useEpisodeThumbnailsInCw.first()
            ChannelSettingsSnapshot(daysCap, dismissed, useEpisodeThumbnails)
        }

        // Both rows from one profile, even if the active one changes between the two reads.
        val profileId = profileManager.currentProfileId()
        val inProgressItems = runSuspendCatching { cwEnrichmentCache.getInProgressSnapshot(profileId) }
            .getOrDefault(emptyList())
        val nextUpItems = runSuspendCatching { cwEnrichmentCache.getNextUpSnapshot(profileId) }
            .getOrDefault(emptyList())

        val posterPattern = patternForScreen(
            layoutPreferenceDataStore.customPosterUrlPattern.first(),
            CustomPosterScreen.TV_RECOMMENDATIONS,
            layoutPreferenceDataStore.customPosterEnabledScreens.first()
        )
        val channelItems = buildChannelItems(inProgressItems, nextUpItems, resolvedSettings)
            .withCustomPosterArt(posterPattern)

        Log.d(
            TAG,
            "Reconciling from cache: ${channelItems.size} items " +
                "(${inProgressItems.size} in-progress, ${nextUpItems.size} next-up raw)"
        )
        manager.reconcile(channelItems)

        // Release alerts go up as "New" rather than "Next" (#657).
        val newEpisodeIds = nextUpItems
            .filter { it.isReleaseAlert }
            .mapTo(mutableSetOf()) { watchNextId(it.contentId, it.season, it.episode) }
        runSuspendCatching {
            tvRecommendationManager.updateWatchNext(channelItems, newEpisodeIds)
        }
    }

    /**
     * Merges in-progress and next-up cached items into a single list of [WatchProgress]
     * suitable for the launcher channel, applying user settings:
     * - Days cap filtering
     * - Dismissed next-up filtering
     * - Unreleased/unaired filtering (next-up items that haven't aired yet are excluded
     *   to avoid showing content that can't be played)
     * - Deduplication (in-progress takes priority over next-up for same contentId)
     */
    private fun buildChannelItems(
        inProgress: List<CachedInProgressItem>,
        nextUp: List<CachedNextUpItem>,
        settings: ChannelSettingsSnapshot
    ): List<WatchProgress> {
        // The same window as Home's row: the active tracking provider's cutoff (only Trakt has
        // one; null means no window).
        val cutoffMs = watchProgressRepository.activeProviderContinueWatchingCutoffEpochMs(
            daysCap = settings.daysCap,
            nowEpochMs = System.currentTimeMillis()
        )
        return buildLauncherChannelItems(inProgress, nextUp, settings, cutoffMs)
    }

    data class ChannelSettingsSnapshot(
        val daysCap: Int,
        val dismissedNextUp: com.fetch.tv.data.local.NextUpDismissals,
        val useEpisodeThumbnails: Boolean
    )
}

/**
 * Pure part of [AndroidTvChannelSyncService.buildChannelItems], with the window's
 * [cutoffMs] (null = no window) already resolved.
 */
internal fun buildLauncherChannelItems(
    inProgress: List<CachedInProgressItem>,
    nextUp: List<CachedNextUpItem>,
    settings: AndroidTvChannelSyncService.ChannelSettingsSnapshot,
    cutoffMs: Long?
): List<WatchProgress> {
    // Filter in-progress items by the window (as Home does, by last watched)
    val filteredInProgress = inProgress
        .filter { cutoffMs == null || it.lastWatched >= cutoffMs }

    // Filter next-up items: exclude unaired (launcher should only show playable content),
    // respect the window and dismissed keys. As on Home, a next-up is judged by its sort
    // timestamp and release alerts are kept whatever the window.
    val filteredNextUp = nextUp
        .filter { it.hasAired }  // Never show unaired in launcher — can't be played
        .filter { isNextUpWithinContinueWatchingWindow(it.sortTimestamp, it.isReleaseAlert, cutoffMs) }
        .filter { !settings.dismissedNextUp.hides(it) }

    // Deduplicate: in-progress wins over next-up for same contentId
    val inProgressContentIds = filteredInProgress.mapTo(mutableSetOf()) { it.contentId }
    val deduplicatedNextUp = filteredNextUp.filter { it.contentId !in inProgressContentIds }

    // Sort: in-progress by lastWatched, next-up by sortTimestamp (which is
    // releaseTimestamp for release alerts, lastWatched for regular next-up).
    // This mirrors the in-app CW order for aired content in both sort modes.
    data class SortableItem(val watchProgress: WatchProgress, val sortKey: Long)

    val inProgressSorted = filteredInProgress.map { item ->
        SortableItem(item.toWatchProgress(settings.useEpisodeThumbnails), item.lastWatched)
    }

    val nextUpSorted = deduplicatedNextUp.map { item ->
        SortableItem(item.toWatchProgress(settings.useEpisodeThumbnails), item.sortTimestamp)
    }

    return (inProgressSorted + nextUpSorted)
        .sortedByDescending { it.sortKey }
        .map { it.watchProgress }
        .distinctBy { it.contentId }
}

/**
 * Converts a [CachedInProgressItem] to [WatchProgress] for the launcher channel.
 */
private fun CachedInProgressItem.toWatchProgress(useEpisodeThumbnails: Boolean): WatchProgress {
    val image = if (useEpisodeThumbnails) {
        episodeThumbnail ?: backdrop
    } else {
        backdrop ?: episodeThumbnail
    }
    return WatchProgress(
        contentId = contentId,
        contentType = contentType,
        name = name,
        poster = poster,
        backdrop = image,
        logo = logo,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        position = position,
        duration = duration,
        lastWatched = lastWatched,
        progressPercent = progressPercent
    )
}

/**
 * Converts a [CachedNextUpItem] to [WatchProgress] for the launcher channel.
 * Next-up items don't have playback position, so they appear as "0% watched"
 * which launchers typically render without a progress bar.
 */
private fun CachedNextUpItem.toWatchProgress(useEpisodeThumbnails: Boolean): WatchProgress {
    val image = if (useEpisodeThumbnails) {
        thumbnail ?: backdrop
    } else {
        backdrop ?: thumbnail
    }
    return WatchProgress(
        contentId = contentId,
        contentType = contentType,
        name = name,
        poster = poster,
        backdrop = image,
        logo = logo,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        position = 0,
        duration = 0,
        lastWatched = sortTimestamp
    )
}
