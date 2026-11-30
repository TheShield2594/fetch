package com.fetch.tv.domain.repository

import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Repository for managing watch progress data.
 */
interface WatchProgressRepository {
    
    /**
     * Get all watch progress items sorted by last watched (most recent first)
     */
    val allProgress: Flow<List<WatchProgress>>
    
    /**
     * Get items currently in progress (not completed, suitable for "Continue Watching")
     */
    val continueWatching: Flow<List<WatchProgress>>

    val watchedItems: Flow<List<WatchedItem>>
        get() = flowOf(emptyList())
    
    /**
     * Get watch progress for a specific content item (movie or series)
     */
    fun getProgress(contentId: String): Flow<WatchProgress?>

    fun getProgress(contentId: String, profileId: Int): Flow<WatchProgress?> =
        getProgress(contentId)
    
    /**
     * Get watch progress for a specific episode
     */
    fun getEpisodeProgress(contentId: String, season: Int, episode: Int): Flow<WatchProgress?>

    fun getEpisodeProgress(
        contentId: String,
        season: Int,
        episode: Int,
        profileId: Int
    ): Flow<WatchProgress?> = getEpisodeProgress(contentId, season, episode)
    
    /**
     * This device's own saved progress for a movie ([season] and [episode] null) or an episode,
     * leaving out anything a tracker or media server synced in; null when this device has none.
     * The player compares it with synced progress to offer both positions (#937).
     */
    fun getDeviceProgress(
        contentId: String,
        season: Int?,
        episode: Int?,
        profileId: Int
    ): Flow<WatchProgress?> = kotlinx.coroutines.flow.flowOf(null)

    /**
     * Get all episode progress for a series as a map of (season, episode) to progress
     */
    fun getAllEpisodeProgress(contentId: String): Flow<Map<Pair<Int, Int>, WatchProgress>>

    fun getAllEpisodeProgress(
        contentId: String,
        profileId: Int
    ): Flow<Map<Pair<Int, Int>, WatchProgress>> = getAllEpisodeProgress(contentId)

    /**
     * Get the aired episode order for a series when available from the current progress backend.
     */
    fun getAiredEpisodeOrder(contentId: String): Flow<List<Pair<Int, Int>>>

    /**
     * Get completed series episode seeds suitable for building a lightweight "Next Up".
     */
    fun observeNextUpSeeds(): Flow<List<WatchProgress>>

    /**
     * Emits true when the remote progress source has completed its initial load.
     */
    fun observeRemoteProgressLoaded(): Flow<Boolean>

    /**
     * Emits immediate optimistic updates that should patch Continue Watching
     * without waiting for the regular progress flows to settle.
     */
    fun observeOptimisticContinueWatchingUpdates(): Flow<WatchProgress>

    suspend fun prepareNextUpSeed(progress: WatchProgress): WatchProgress


    /**
     * Returns whether the item is marked as watched/completed.
     * For series episodes pass both [season] and [episode].
     */
    fun isWatched(contentId: String, videoId: String? = null, season: Int? = null, episode: Int? = null): Flow<Boolean>
    
    fun observeWatchedMovieIds(): Flow<Set<String>>

    /**
     * Apply an optimistic addition or removal to the watched movie IDs set.
     * Used for immediate badge feedback before the backend confirms the change.
     * Pass [add] = true to mark as watched, false to unmark.
     * The [ids] should include all ID variants for the content (e.g. "tmdb:123", "tt1234567").
     */
    fun applyOptimisticWatchedMovie(ids: Set<String>, add: Boolean) {}

    /**
     * Revert a previous optimistic update (e.g. on failure).
     */
    fun revertOptimisticWatchedMovie(ids: Set<String>, add: Boolean) {}

    /**
     * Returns per-show watched episodes from the active source.
     * Empty map when no data is available.
     */
    suspend fun getWatchedShowEpisodes(): Map<String, Set<Pair<Int, Int>>>

    /**
     * Returns sibling ID mapping: each content ID maps to its alternate IDs
     * from the same show (e.g. IMDB ↔ TMDB). Empty map for non-Trakt sources.
     */
    suspend fun getShowIdSiblings(): Map<String, Set<String>>

    fun isWatchedByVideoId(videoId: String, episode: Int): Boolean? = null

    /**
     * Episodes this profile marked watched in Fetch, with when, whatever the active tracking
     * source. Empty map when there are none.
     */
    suspend fun getLocalWatchedEpisodeTimes(contentId: String): Map<Pair<Int, Int>, Long> = emptyMap()

    /**
     * Save or update watch progress
     */
    suspend fun saveProgress(progress: WatchProgress, syncRemote: Boolean = true)

    suspend fun saveProgress(
        progress: WatchProgress,
        profileId: Int,
        syncRemote: Boolean = true
    ) = saveProgress(progress, syncRemote)

    /**
     * Save or update multiple watch progress entries in a single batch.
     */
    suspend fun saveProgressBatch(progressList: List<WatchProgress>, syncRemote: Boolean = true)
    
    suspend fun removeProgress(contentId: String, season: Int? = null, episode: Int? = null)

    /**
     * [removeProgress] for [profileId] rather than whichever profile is active when the write
     * runs. Trackers are signed in per profile, so their removal is skipped when [profileId]
     * is no longer active; the local delete always goes to [profileId].
     */
    suspend fun removeProgress(
        contentId: String,
        season: Int?,
        episode: Int?,
        profileId: Int
    ) = removeProgress(contentId, season, episode)

    suspend fun removeFromHistory(contentId: String, videoId: String? = null, season: Int? = null, episode: Int? = null)

    /**
     * [removeFromHistory], waiting for every connected tracker and media server to answer. Returns
     * whether all of them accepted the removal; when one didn't, this TV's own record is put back
     * to watched, so the caller can show the mark as it really stands. The other trackers' answers
     * stand: nothing is sent to undo them.
     */
    suspend fun removeFromHistoryConfirmed(
        contentId: String,
        videoId: String? = null,
        season: Int? = null,
        episode: Int? = null
    ): Boolean {
        removeFromHistory(contentId, videoId, season, episode)
        return true
    }

    /**
     * Mark content as completed
     */
    suspend fun markAsCompleted(progress: WatchProgress, broadcastTrackingHistory: Boolean = true)

    suspend fun markAsCompleted(
        progress: WatchProgress,
        profileId: Int,
        broadcastTrackingHistory: Boolean = true
    ) = markAsCompleted(progress, broadcastTrackingHistory)

    /**
     * [markAsCompleted] with the trackers told, waiting for every connected tracker and media
     * server to answer. Returns whether all of them accepted it; when one didn't, this TV's own
     * record of the watch is taken back, so the caller can show the mark as it really stands. The
     * other trackers' answers stand: nothing is sent to undo them.
     */
    suspend fun markAsCompletedConfirmed(progress: WatchProgress): Boolean {
        markAsCompleted(progress, broadcastTrackingHistory = true)
        return true
    }

    /**
     * Mark multiple episodes as completed in a single batch operation.
     * More efficient than calling [markAsCompleted] in a loop.
     */
    suspend fun markAsCompletedBatch(progressList: List<WatchProgress>)

    /**
     * Marks [progressList] completed at the times [watchedAt] gives, instead of now — for a watch
     * logged after the fact ("Mark watched on…"). [dateUnknown] records that the viewer doesn't
     * know when; the times are then only used to order the history.
     */
    suspend fun markAsCompletedAt(
        progressList: List<WatchProgress>,
        watchedAt: (WatchProgress) -> Long,
        dateUnknown: Boolean = false
    ) = markAsCompletedBatch(progressList)

    /**
     * Remove multiple episodes from history in a single batch operation.
     */
    suspend fun removeFromHistoryBatch(
        contentId: String,
        videoId: String?,
        episodes: List<Triple<Int, Int, String?>>
    )
    
    /**
     * Clear all watch progress
     */
    suspend fun clearAll()

    /**
     * Returns true if the show is dropped/hidden from progress on the active source.
     */
    fun isDroppedShow(contentId: String): Boolean

    fun hasActiveTrackingProgressProvider(): Boolean

    /**
     * The tracking service progress currently comes from, by its provider id name (such as
     * `TRAKT`), or null for this TV's own history.
     */
    suspend fun activeTrackingProviderName(): String? = null
    fun activeProviderOwnsCompletedHistoryProjection(): Boolean
    fun activeProviderContinueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long?
    fun shouldUseAsNextUpSeed(progress: WatchProgress, nowEpochMs: Long): Boolean
    suspend fun normalizeParentContentId(parentContentId: String, videoId: String?): String

    suspend fun normalizeParentContentId(
        parentContentId: String,
        videoId: String?,
        profileId: Int
    ): String = normalizeParentContentId(parentContentId, videoId)
}
